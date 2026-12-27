package fr.loupe.index;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.time.LocalDate;

/** Recherche dans un état figé de l'index. Classement BM25, un mot du titre comptant davantage. */
public final class Searcher {
  private static final double K1 = 1.2;
  private static final double B = 0.75;
  private static final double[] WEIGHT = {3, 1};

  public enum Sort { RELEVANCE, DATE }

  /** visible : les seules collections prises en compte, y compris dans les totaux et les suggestions. Ensembles vides : pas de filtre. */
  public record Request(Query query, Set<Long> visible, Set<Long> collections, Set<Integer> types, Set<Integer> years, Sort sort, int offset, int limit) {}

  public record Hit(long id, double score) {}

  /** Totaux par valeur. Ceux d'un critère ignorent le filtre posé sur ce critère, pour montrer ce que donnerait un autre choix. */
  public record Result(int total, List<Hit> hits, Map<Long, Integer> collections, Map<Integer, Integer> types, Map<Integer, Integer> years) {}

  /** Documents d'un segment, par rang croissant, avec leur score. */
  private record Matches(int[] docs, double[] scores, int size) {}

  private record Candidate(long id, double score, int day) {}

  private final Index.Snapshot snapshot;

  public Searcher(Index index) {
    snapshot = index.snapshot();
  }

  public Result search(Request r) {
    var parts = snapshot.parts();
    var order = r.sort == Sort.DATE ? Comparator.comparingInt(Candidate::day).thenComparingDouble(Candidate::score) : Comparator.comparingDouble(Candidate::score).thenComparingInt(Candidate::day);
    var worst = order.thenComparingLong(Candidate::id);
    var best = new PriorityQueue<>(worst);
    int wanted = r.offset + r.limit;
    int total = 0;
    var collections = new HashMap<Long, Integer>();
    var types = new HashMap<Integer, Integer>();
    var years = new TreeMap<Integer, Integer>(Comparator.reverseOrder());
    var found = matches(r.query);
    for (int p = 0; p < parts.size(); p++) {
      var segment = parts.get(p).segment();
      var deleted = parts.get(p).deleted();
      var matches = found.get(p);
      for (int i = 0; i < matches.size; i++) {
        int doc = matches.docs[i];
        if (deleted.get(doc) || !r.visible.contains(segment.collections[doc])) continue;
        long collection = segment.collections[doc];
        int type = segment.types[doc];
        int year = year(segment.days[doc]);
        boolean inCollection = r.collections.isEmpty() || r.collections.contains(collection);
        boolean inType = r.types.isEmpty() || r.types.contains(type);
        boolean inYear = r.years.isEmpty() || r.years.contains(year);
        if (inType && inYear) collections.merge(collection, 1, Integer::sum);
        if (inCollection && inYear) types.merge(type, 1, Integer::sum);
        if (inCollection && inType && year != 0) years.merge(year, 1, Integer::sum);
        if (!inCollection || !inType || !inYear) continue;
        total++;
        best.add(new Candidate(segment.ids[doc], matches.scores[i], segment.days[doc]));
        if (best.size() > wanted) best.poll();
      }
    }
    var hits = best.stream().sorted(worst.reversed()).skip(r.offset).map(c -> new Hit(c.id, c.score)).toList();
    return new Result(total, hits, collections, types, years);
  }

  /** 0 : sans date. */
  private static int year(int day) {
    return day == Document.NO_DAY ? 0 : LocalDate.ofEpochDay(day).getYear();
  }

  // Un tableau de résultats par segment, à chaque étape

  private List<Matches> matches(Query query) {
    List<Matches> result = null;
    for (var group : query.groups()) {
      List<Matches> any = null;
      for (var leaf : group) any = any == null ? leaf(leaf) : combine(any, leaf(leaf), Searcher::union);
      result = result == null ? any : combine(result, any, Searcher::intersection);
    }
    if (result == null) result = snapshot.parts().stream().map(p -> new Matches(range(p.segment().count), new double[p.segment().count], p.segment().count)).toList();
    for (var leaf : query.excluded()) result = combine(result, leaf(leaf), Searcher::without);
    return result;
  }

  private static int[] range(int n) {
    var all = new int[n];
    for (int i = 0; i < n; i++) all[i] = i;
    return all;
  }

  private static List<Matches> combine(List<Matches> a, List<Matches> b, java.util.function.BinaryOperator<Matches> how) {
    var result = new ArrayList<Matches>();
    for (int i = 0; i < a.size(); i++) result.add(how.apply(a.get(i), b.get(i)));
    return result;
  }

  private List<Matches> leaf(Query.Leaf leaf) {
    if (leaf.field() >= 0) return score(leaf, leaf.field());
    var result = score(leaf, 0);
    for (int f = 1; f < Segment.FIELDS; f++) result = combine(result, score(leaf, f), Searcher::union);
    return result;
  }

  private List<Matches> score(Query.Leaf leaf, int field) {
    var found = new ArrayList<Matches>();
    long documents = 0;
    long length = 0;
    int frequency = 0;
    for (var part : snapshot.parts()) {
      var m = leaf.prefix() ? prefix(part.segment(), field, leaf.terms().getFirst()) : sequence(part.segment(), field, leaf.terms(), leaf.places());
      found.add(m);
      frequency += m.size;
      documents += part.segment().count;
      for (int n : part.segment().lengths[field]) length += n;
    }
    double idf = Math.log(1 + (documents - frequency + 0.5) / (frequency + 0.5));
    double average = Math.max(1, (double) length / Math.max(1, documents));
    for (int s = 0; s < found.size(); s++) {
      var lengths = snapshot.parts().get(s).segment().lengths[field];
      var m = found.get(s);
      for (int i = 0; i < m.size; i++) {
        double count = m.scores[i];
        m.scores[i] = WEIGHT[field] * idf * count * (K1 + 1) / (count + K1 * (1 - B + B * lengths[m.docs[i]] / average));
      }
    }
    return found;
  }

  /** Nombre de fois où les termes apparaissent aux places voulues les uns par rapport aux autres. */
  private static Matches sequence(Segment segment, int field, List<String> terms, List<Integer> places) {
    var lists = new Postings[terms.size()];
    int smallest = Integer.MAX_VALUE;
    for (int i = 0; i < lists.length; i++) {
      int term = segment.fields[field].find(terms.get(i));
      if (term < 0) return new Matches(new int[0], new double[0], 0);
      lists[i] = segment.postings(field, term);
      smallest = Math.min(smallest, segment.fields[field].docs()[term]);
    }
    var docs = new int[smallest];
    var counts = new double[smallest];
    int size = 0;
    if (lists.length == 1) {
      for (var list = lists[0]; list.next(); size++) {
        docs[size] = list.doc;
        counts[size] = list.count;
      }
      return new Matches(docs, counts, size);
    }
    if (!lists[0].next()) return new Matches(docs, counts, 0);
    search:
    while (true) {
      int target = lists[0].doc;
      for (int i = 1; i < lists.length; i++) {
        while (lists[i].doc < target) if (!lists[i].next()) break search;
        if (lists[i].doc > target) {
          while (lists[0].doc < lists[i].doc) if (!lists[0].next()) break search;
          continue search;
        }
      }
      var starts = lists[0].positions();
      int left = starts.length;
      for (int i = 1; i < lists.length && left > 0; i++) {
        var there = lists[i].positions();
        int kept = 0;
        for (int j = 0; j < left; j++) if (Arrays.binarySearch(there, starts[j] + places.get(i)) >= 0) starts[kept++] = starts[j];
        left = kept;
      }
      if (left > 0) {
        docs[size] = target;
        counts[size++] = left;
      }
      if (!lists[0].next()) break;
    }
    return new Matches(docs, counts, size);
  }

  /** Tous les termes qui commencent ainsi, comptés comme un seul. */
  private static Matches prefix(Segment segment, int field, String start) {
    var counts = new int[segment.count];
    var present = new BitSet(segment.count);
    var terms = segment.fields[field].terms();
    for (int t = segment.fields[field].from(start); t < terms.length && terms[t].startsWith(start); t++) {
      for (var list = segment.postings(field, t); list.next(); ) {
        counts[list.doc] += list.count;
        present.set(list.doc);
      }
    }
    var docs = present.stream().toArray();
    return new Matches(docs, Arrays.stream(docs).mapToDouble(d -> counts[d]).toArray(), docs.length);
  }

  private static Matches union(Matches a, Matches b) {
    var docs = new int[a.size + b.size];
    var scores = new double[docs.length];
    int size = 0;
    for (int i = 0, j = 0; i < a.size || j < b.size; size++) {
      int doc = Math.min(i < a.size ? a.docs[i] : Integer.MAX_VALUE, j < b.size ? b.docs[j] : Integer.MAX_VALUE);
      docs[size] = doc;
      if (i < a.size && a.docs[i] == doc) scores[size] += a.scores[i++];
      if (j < b.size && b.docs[j] == doc) scores[size] += b.scores[j++];
    }
    return new Matches(docs, scores, size);
  }

  private static Matches intersection(Matches a, Matches b) {
    int size = 0;
    for (int i = 0, j = 0; i < a.size && j < b.size; ) {
      if (a.docs[i] < b.docs[j]) i++;
      else if (a.docs[i] > b.docs[j]) j++;
      else {
        // Écrit dans a, dont les cases déjà lues ne servent plus.
        a.docs[size] = a.docs[i];
        a.scores[size++] = a.scores[i++] + b.scores[j++];
      }
    }
    return new Matches(a.docs, a.scores, size);
  }

  private static Matches without(Matches a, Matches b) {
    int size = 0;
    for (int i = 0, j = 0; i < a.size; i++) {
      while (j < b.size && b.docs[j] < a.docs[i]) j++;
      if (j < b.size && b.docs[j] == a.docs[i]) continue;
      a.docs[size] = a.docs[i];
      a.scores[size++] = a.scores[i];
    }
    return new Matches(a.docs, a.scores, size);
  }

  // Suggestions

  /**
   * Mot connu le plus proche d'un mot introuvable. Ne propose que des mots présents dans un document visible : sinon une
   * faute de frappe volontaire permettrait de sonder les documents des autres.
   */
  public String correction(String term, Set<Long> visible) {
    int allowed = term.length() <= 3 ? 0 : term.length() <= 6 ? 1 : 2;
    if (allowed == 0 || term.chars().anyMatch(Character::isDigit)) return null;
    record Near(String term, String word, int distance) {}
    var near = new HashMap<String, Near>();
    for (var part : snapshot.parts()) {
      for (var dictionary : part.segment().fields) {
        for (int i = 0; i < dictionary.terms().length; i++) {
          var other = dictionary.terms()[i];
          if (Math.abs(other.length() - term.length()) > allowed || near.containsKey(other)) continue;
          int distance = distance(term, other, allowed);
          if (distance <= allowed) near.put(other, new Near(other, dictionary.words()[i], distance));
        }
      }
    }
    String best = null;
    int bestDistance = Integer.MAX_VALUE;
    int bestCount = 0;
    for (var n : near.values()) {
      if (n.distance > bestDistance) continue;
      int count = visibleCount(n.term, d -> visible.contains(d));
      if (count == 0) continue;
      if (n.distance < bestDistance || count > bestCount || count == bestCount && n.word.compareTo(best) < 0) {
        best = n.word;
        bestDistance = n.distance;
        bestCount = count;
      }
    }
    return best;
  }

  public boolean known(String term, Set<Long> visible) {
    return visibleCount(term, visible::contains) > 0;
  }

  private int visibleCount(String term, Predicate<Long> visible) {
    int count = 0;
    for (var part : snapshot.parts()) {
      for (int f = 0; f < Segment.FIELDS; f++) {
        int t = part.segment().fields[f].find(term);
        if (t < 0) continue;
        for (var list = part.segment().postings(f, t); list.next(); ) if (!part.deleted().get(list.doc) && visible.test(part.segment().collections[list.doc])) count++;
      }
    }
    return count;
  }

  /** Lettres à ajouter, ôter, changer ou intervertir. S'arrête dès que limit est dépassé. */
  static int distance(String a, String b, int limit) {
    int[] before = new int[b.length() + 1];
    int[] last = new int[b.length() + 1];
    int[] row = new int[b.length() + 1];
    for (int j = 0; j <= b.length(); j++) last[j] = j;
    for (int i = 1; i <= a.length(); i++) {
      row[0] = i;
      int least = i;
      for (int j = 1; j <= b.length(); j++) {
        int d = Math.min(Math.min(last[j], row[j - 1]) + 1, last[j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1));
        if (i > 1 && j > 1 && a.charAt(i - 1) == b.charAt(j - 2) && a.charAt(i - 2) == b.charAt(j - 1)) d = Math.min(d, before[j - 2] + 1);
        row[j] = d;
        least = Math.min(least, d);
      }
      if (least > limit) return limit + 1;
      var spare = before;
      before = last;
      last = row;
      row = spare;
    }
    return last[b.length()];
  }

  // Ressemblance

  /** Documents qui partagent les mots les plus caractéristiques de celui-ci. */
  public List<Hit> similar(long id, String title, String body, Set<Long> visible, int limit) {
    var counts = new HashMap<String, Integer>();
    for (var t : Analyzer.analyze(title + "\n" + body)) if (t.term().length() > 2) counts.merge(t.term(), 1, Integer::sum);
    int documents = snapshot.parts().stream().mapToInt(p -> p.segment().count).sum();
    record Weighted(String term, double weight) {}
    var chosen = counts.entrySet().stream().map(e -> {
      int frequency = snapshot.parts().stream().mapToInt(p -> {
        var d = p.segment().fields[Segment.BODY];
        int i = d.find(e.getKey());
        return i < 0 ? 0 : d.docs()[i];
      }).sum();
      // Un mot présent dans plus de la moitié des documents, ou dans celui-ci seulement, ne rapproche rien.
      return new Weighted(e.getKey(), frequency < 2 || frequency * 2 > documents && documents > 10 ? 0 : (1 + Math.log(e.getValue())) * Math.log((double) documents / frequency + 1));
    }).filter(w -> w.weight > 0).sorted(Comparator.comparingDouble(Weighted::weight).reversed().thenComparing(Weighted::term)).limit(20).map(w -> Query.Leaf.word(-1, w.term, w.term)).toList();
    if (chosen.isEmpty()) return List.of();
    var result = search(new Request(new Query(List.of(chosen), List.of()), visible, Set.of(), Set.of(), Set.of(), Sort.RELEVANCE, 0, limit + 1));
    if (result.hits.isEmpty()) return List.of();
    // Le premier est d'ordinaire le document lui-même : ce qui en est très loin ne partage que des mots de hasard.
    double least = result.hits.getFirst().score * 0.2;
    return result.hits.stream().filter(h -> h.id != id && h.score >= least).limit(limit).toList();
  }
}
