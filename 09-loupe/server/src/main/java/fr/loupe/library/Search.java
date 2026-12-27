package fr.loupe.library;

import fr.loupe.Db;
import fr.loupe.extract.Type;
import fr.loupe.index.Analyzer;
import fr.loupe.index.Highlighter;
import fr.loupe.index.Highlighter.Mark;
import fr.loupe.index.Index;
import fr.loupe.index.Query;
import fr.loupe.index.Searcher;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** Répond aux recherches : l'index dit quels documents, la base donne leur contenu. */
public final class Search {
  private static final int PAGE = 10;
  private static final int SNIPPET = 260;

  public record Request(String text, Set<Long> collections, Set<Type> types, Set<Integer> years, Searcher.Sort sort, int page) {}

  /** page : celle de l'extrait, null s'il n'y en a qu'une. cut : le texte continue après l'extrait. */
  public record Hit(long id, String title, List<Mark> titleMarks, long collectionId, Type type, LocalDate day, int pages, Integer page, Highlighter.Snippet snippet, boolean cut) {}

  public record Count(String value, String label, int count) {}

  /** correction : la question, mots inconnus remplacés, quand rien n'a été trouvé. */
  public record Answer(int total, int pages, List<Hit> hits, List<Count> collections, List<Count> types, List<Count> years, String correction) {}

  public record PageText(String text, List<Mark> marks) {}

  public record Similar(long id, String title, Type type, LocalDate day) {}

  private record Row(String title, long collection, Type type, LocalDate day, int pages, String body) {}

  private final Db db;
  private final Index index;
  private final Collections collections;
  private final Documents documents;

  public Search(Db db, Index index, Collections collections, Documents documents) {
    this.db = db;
    this.index = index;
    this.collections = collections;
    this.documents = documents;
  }

  public Answer search(long account, Request request) {
    var names = collections.visible(account);
    var query = Query.parse(request.text);
    // Seulement des mots vides ou de la ponctuation : ne pas répondre « tout ».
    if (query.isEmpty() && !request.text.isBlank()) return new Answer(0, 0, List.of(), List.of(), List.of(), List.of(), null);
    var searcher = new Searcher(index);
    int page = Math.clamp(request.page, 1, 100);
    var result = searcher.search(new Searcher.Request(query, names.keySet(), request.collections, request.types.stream().map(Type::ordinal).collect(Collectors.toSet()), request.years, query.isEmpty() ? Searcher.Sort.DATE : request.sort, (page - 1) * PAGE, PAGE));
    // L'index peut avoir une seconde de retard sur la base : c'est elle qui décide de ce qui est visible.
    var rows = rows(result.hits().stream().map(Searcher.Hit::id).toList(), names.keySet());
    var hits = result.hits().parallelStream().filter(h -> rows.containsKey(h.id())).map(h -> hit(h.id(), rows.get(h.id()), query)).toList();
    return new Answer(result.total(), Math.min(100, (result.total() + PAGE - 1) / PAGE), hits,
        counts(result.collections(), Object::toString, names::get), counts(result.types(), t -> Type.values()[t].name(), t -> null),
        result.years().entrySet().stream().map(e -> new Count(e.getKey().toString(), null, e.getValue())).toList(),
        result.total() == 0 ? correction(request.text, searcher, names.keySet()) : null);
  }

  private static <K> List<Count> counts(Map<K, Integer> totals, java.util.function.Function<K, String> value, java.util.function.Function<K, String> label) {
    return totals.entrySet().stream().map(e -> new Count(value.apply(e.getKey()), label.apply(e.getKey()), e.getValue())).sorted(Comparator.comparingInt(Count::count).reversed().thenComparing(Count::value)).toList();
  }

  private Map<Long, Row> rows(List<Long> ids, Set<Long> visible) {
    if (ids.isEmpty()) return Map.of();
    return db.tx(tx -> tx.query("SELECT id, title, collection_id, type, day, pages, body FROM document WHERE id = ANY (?) AND collection_id = ANY (?)",
        r -> Map.entry(r.getLong(1), new Row(r.getString(2), r.getLong(3), Type.values()[r.getInt(4)], r.getObject(5, LocalDate.class), r.getInt(6), r.getString(7))), ids.toArray(Long[]::new), visible.toArray(Long[]::new)))
        .stream().collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
  }

  private static Hit hit(long id, Row row, Query query) {
    var marks = Highlighter.marks(row.body, query, 1);
    var snippet = Highlighter.snippet(row.body, marks, SNIPPET);
    Integer page = marks.isEmpty() || row.pages < 2 ? null : 1 + (int) row.body.substring(0, snippet.offset() + snippet.marks().stream().mapToInt(Mark::start).findFirst().orElse(0)).chars().filter(c -> c == '\f').count();
    return new Hit(id, row.title, Highlighter.marks(row.title, query, 0), row.collection, row.type, row.day, row.pages, page, snippet, snippet.offset() + snippet.text().length() < row.body.length());
  }

  private static String correction(String text, Searcher searcher, Set<Long> visible) {
    var result = new StringBuilder(text);
    boolean changed = false;
    for (var token : Analyzer.analyze(text).reversed()) {
      char after = token.end() < text.length() ? text.charAt(token.end()) : ' ';
      if (after == ':' || after == '*' || searcher.known(token.term(), visible)) continue;
      var better = searcher.correction(token.term(), visible);
      if (better == null) continue;
      result.replace(token.start(), token.end(), better);
      changed = true;
    }
    return changed ? result.toString() : null;
  }

  /** Texte d'un document, page par page, avec ce qui répond à la question. */
  public List<PageText> text(long account, long id, String text) {
    var body = documents.body(id, account);
    var marks = Highlighter.marks(body, Query.parse(text), 1);
    var pages = new ArrayList<PageText>();
    int from = 0;
    int next = 0;
    while (from <= body.length()) {
      int to = body.indexOf('\f', from);
      if (to < 0) to = body.length();
      var here = new ArrayList<Mark>();
      while (next < marks.size() && marks.get(next).start() < to) {
        var m = marks.get(next++);
        here.add(new Mark(m.start() - from, Math.min(m.end(), to) - from, m.leaf()));
      }
      pages.add(new PageText(body.substring(from, to), here));
      from = to + 1;
    }
    return pages;
  }

  public List<Similar> similar(long account, long id) {
    var document = documents.get(id, account);
    var visible = collections.visible(account).keySet();
    var ids = new Searcher(index).similar(id, document.title(), documents.body(id, account), visible, 5).stream().map(Searcher.Hit::id).toList();
    var rows = rows(ids, visible);
    return ids.stream().filter(rows::containsKey).map(i -> new Similar(i, rows.get(i).title, rows.get(i).type, rows.get(i).day)).toList();
  }
}
