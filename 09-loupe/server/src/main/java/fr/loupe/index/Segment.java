package fr.loupe.index;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.TreeMap;
import java.util.zip.CRC32C;

/**
 * Fichier d'index immuable. Les listes de documents restent sur le disque, projetées en mémoire par le système ; le
 * dictionnaire et les attributs des documents sont chargés à l'ouverture.
 *
 * <p>Contenu : listes de tous les termes, dictionnaire de chaque champ, documents, position des tables, somme de contrôle.
 */
final class Segment {
  static final int TITLE = 0;
  static final int BODY = 1;
  static final int FIELDS = 2;
  private static final long MAGIC = 0x4c4f5550_00000001L;
  private static final int FOOTER = 8 * (FIELDS + 2) + 8;

  /** Termes d'un champ, triés. word garde une forme lisible du terme, pour les suggestions. */
  record Dictionary(String[] terms, String[] words, int[] docs, int[] offsets) {
    int find(String term) {
      return Arrays.binarySearch(terms, term);
    }

    /** Premier terme qui vaut term ou le suit. */
    int from(String term) {
      int i = find(term);
      return i >= 0 ? i : -i - 1;
    }
  }

  final int number;
  final long size;
  final int count;
  final long[] ids;
  final long[] collections;
  final int[] types;
  final int[] days;
  final int[][] lengths = new int[FIELDS][];
  final Dictionary[] fields = new Dictionary[FIELDS];
  private final ByteBuffer data;
  private final HashMap<Long, Integer> byId;

  private Segment(int number, ByteBuffer data) {
    this.number = number;
    this.data = data;
    size = data.limit();
    int footer = data.limit() - FOOTER;
    for (int f = 0; f < FIELDS; f++) {
      var in = new Bytes(data, Math.toIntExact(data.getLong(footer + 8 * f)));
      int n = in.number();
      var d = new Dictionary(new String[n], new String[n], new int[n], new int[n]);
      for (int i = 0; i < n; i++) {
        d.terms[i] = in.text();
        d.words[i] = in.text();
        d.docs[i] = in.number();
        d.offsets[i] = (i == 0 ? 0 : d.offsets[i - 1]) + in.number();
      }
      fields[f] = d;
    }
    var in = new Bytes(data, Math.toIntExact(data.getLong(footer + 8 * FIELDS)));
    count = in.number();
    ids = new long[count];
    collections = new long[count];
    types = new int[count];
    days = new int[count];
    byId = HashMap.newHashMap(count);
    for (int f = 0; f < FIELDS; f++) lengths[f] = new int[count];
    for (int i = 0; i < count; i++) {
      ids[i] = in.wide();
      collections[i] = in.wide();
      types[i] = in.number();
      days[i] = in.number();
      for (int f = 0; f < FIELDS; f++) lengths[f][i] = in.number();
      byId.put(ids[i], i);
    }
  }

  static Path file(Path folder, int number) {
    return folder.resolve("segment-" + number);
  }

  static Segment open(Path folder, int number) throws IOException {
    try (var channel = FileChannel.open(file(folder, number), StandardOpenOption.READ)) {
      var data = channel.map(FileChannel.MapMode.READ_ONLY, 0, channel.size());
      int end = data.limit() - 8;
      if (end < FOOTER - 8) throw new IOException("fichier trop court");
      var sum = new CRC32C();
      sum.update(data.slice(0, end));
      if (sum.getValue() != data.getLong(end) || data.getLong(end - 8) != MAGIC) throw new IOException("somme de contrôle fausse");
      return new Segment(number, data);
    } catch (IOException | RuntimeException e) {
      throw new CorruptIndexException("Segment " + number + " illisible", e);
    }
  }

  /** Rang d'un document, ou -1. */
  int rank(long id) {
    return byId.getOrDefault(id, -1);
  }

  Postings postings(int field, int term) {
    return new Postings(new Bytes(data, fields[field].offsets[term]), fields[field].docs[term]);
  }

  // Écriture

  private static final class Terms {
    final ArrayList<int[]> positions = new ArrayList<>();
    final ArrayList<Integer> docs = new ArrayList<>();
    String word;
  }

  static void write(Path folder, int number, List<Document> documents) throws IOException {
    try (var out = new Writer(folder, number)) {
      var lengths = new int[FIELDS][documents.size()];
      for (int f = 0; f < FIELDS; f++) {
        var terms = new TreeMap<String, Terms>();
        for (int i = 0; i < documents.size(); i++) {
          var tokens = Analyzer.analyze(f == TITLE ? documents.get(i).title() : documents.get(i).body());
          lengths[f][i] = tokens.size();
          var positions = new HashMap<String, List<Integer>>();
          for (var t : tokens) {
            positions.computeIfAbsent(t.term(), x -> new ArrayList<>()).add(t.position());
            var entry = terms.computeIfAbsent(t.term(), x -> new Terms());
            if (entry.word == null) entry.word = t.word().toLowerCase(java.util.Locale.ROOT);
          }
          for (var p : positions.entrySet()) {
            var entry = terms.get(p.getKey());
            entry.docs.add(i);
            entry.positions.add(p.getValue().stream().mapToInt(Integer::intValue).toArray());
          }
        }
        for (var t : terms.entrySet()) {
          out.term(t.getKey(), t.getValue().word);
          for (int i = 0; i < t.getValue().docs.size(); i++) out.posting(t.getValue().docs.get(i), t.getValue().positions.get(i));
        }
        out.endField();
      }
      for (int i = 0; i < documents.size(); i++) {
        var d = documents.get(i);
        out.document(d.id(), d.collection(), d.type(), d.day(), lengths[TITLE][i], lengths[BODY][i]);
      }
      out.finish();
    }
  }

  /** Réunit plusieurs segments en un, sans les documents supprimés. Ne relit pas les textes d'origine. */
  static void merge(Path folder, int number, List<Segment> segments, List<BitSet> deleted) throws IOException {
    var ranks = new int[segments.size()][];
    int total = 0;
    for (int s = 0; s < ranks.length; s++) {
      ranks[s] = new int[segments.get(s).count];
      for (int i = 0; i < ranks[s].length; i++) ranks[s][i] = deleted.get(s).get(i) ? -1 : total++;
    }
    try (var out = new Writer(folder, number)) {
      for (int f = 0; f < FIELDS; f++) {
        var at = new int[ranks.length];
        while (true) {
          String term = null;
          for (int s = 0; s < at.length; s++) {
            var terms = segments.get(s).fields[f].terms;
            if (at[s] < terms.length && (term == null || terms[at[s]].compareTo(term) < 0)) term = terms[at[s]];
          }
          if (term == null) break;
          for (int s = 0; s < at.length; s++) {
            var dictionary = segments.get(s).fields[f];
            if (at[s] == dictionary.terms.length || !dictionary.terms[at[s]].equals(term)) continue;
            var postings = segments.get(s).postings(f, at[s]);
            while (postings.next()) {
              int rank = ranks[s][postings.doc];
              if (rank < 0) continue;
              // Un terme dont tous les documents sont supprimés n'est ainsi jamais écrit.
              out.term(term, dictionary.words[at[s]]);
              out.posting(rank, postings.positions());
            }
            at[s]++;
          }
        }
        out.endField();
      }
      for (int s = 0; s < ranks.length; s++) {
        var from = segments.get(s);
        for (int i = 0; i < from.count; i++) if (ranks[s][i] >= 0) out.document(from.ids[i], from.collections[i], from.types[i], from.days[i], from.lengths[TITLE][i], from.lengths[BODY][i]);
      }
      out.finish();
    }
  }

  private static final class Writer implements AutoCloseable {
    private record Term(String term, String word, int offset, int docs) {}

    private record Row(long id, long collection, int type, int day, int title, int body) {}

    private final Output out;
    private final List<List<Term>> fields = new ArrayList<>(List.of(new ArrayList<>()));
    private final List<Row> rows = new ArrayList<>();
    private String term;
    private String word;
    private int offset;
    private int docs;
    private int last;

    Writer(Path folder, int number) throws IOException {
      out = new Output(file(folder, number));
    }

    void term(String next, String surface) {
      if (next.equals(term)) return;
      endTerm();
      term = next;
      word = surface;
      offset = Math.toIntExact(out.position());
      docs = 0;
      last = -1;
    }

    private void endTerm() {
      if (term != null) fields.getLast().add(new Term(term, word, offset, docs));
      term = null;
    }

    void endField() {
      endTerm();
      fields.add(new ArrayList<>());
    }

    void posting(int doc, int[] positions) throws IOException {
      out.number(doc - last - 1);
      last = doc;
      docs++;
      out.number(positions.length - 1);
      int before = 0;
      for (int p : positions) {
        out.number(p - before);
        before = p;
      }
    }

    void document(long id, long collection, int type, int day, int title, int body) {
      rows.add(new Row(id, collection, type, day, title, body));
    }

    void finish() throws IOException {
      var tables = new long[FIELDS + 1];
      for (int f = 0; f < FIELDS; f++) {
        tables[f] = out.position();
        out.number(fields.get(f).size());
        int before = 0;
        for (var t : fields.get(f)) {
          out.text(t.term);
          out.text(t.word);
          out.number(t.docs);
          out.number(t.offset - before);
          before = t.offset;
        }
      }
      tables[FIELDS] = out.position();
      out.number(rows.size());
      for (var r : rows) {
        out.wide(r.id);
        out.wide(r.collection);
        out.number(r.type);
        out.number(r.day);
        out.number(r.title);
        out.number(r.body);
      }
      for (long table : tables) out.wide(table);
      out.wide(MAGIC);
      out.finish();
    }

    @Override
    public void close() throws IOException {
      out.close();
    }
  }
}
