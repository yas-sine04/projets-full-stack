package fr.loupe.index;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class IndexTest {
  private static final Set<Long> ALL = Set.of(1L, 2L, 3L);
  // Peu de mots différents : les expressions et les intersections tombent souvent juste.
  private static final String[] WORDS = {"bail", "loyer", "charges", "garage", "factures", "facturation", "contrat", "de", "eau", "avenant", "2024", "travaux", "d'eau"};
  @TempDir Path folder;

  private static Document document(long id, String title, String body) {
    return new Document(id, 1, 0, Document.NO_DAY, title, body);
  }

  private static Searcher.Result search(Index index, String query, Set<Long> visible) {
    return new Searcher(index).search(new Searcher.Request(Query.parse(query), visible, Set.of(), Set.of(), Set.of(), Searcher.Sort.RELEVANCE, 0, 100_000));
  }

  private static List<Long> ids(Index index, String query) {
    return search(index, query, ALL).hits().stream().map(Searcher.Hit::id).toList();
  }

  private static String phrase(Random random, int words) {
    return IntStream.range(0, words).mapToObj(i -> WORDS[random.nextInt(WORDS.length)]).collect(Collectors.joining(" "));
  }

  private static Document random(Random random, long id) {
    int day = random.nextInt(5) == 0 ? Document.NO_DAY : 19_000 + random.nextInt(1_500);
    return new Document(id, 1 + random.nextInt(4), random.nextInt(3), day, phrase(random, random.nextInt(4)), phrase(random, random.nextInt(25)));
  }

  private static String randomQuery(Random random) {
    var text = new StringBuilder();
    for (int i = 0; i <= random.nextInt(3); i++) {
      if (i > 0 && random.nextInt(4) == 0) text.append("OU ");
      if (random.nextInt(5) == 0) text.append('-');
      if (random.nextInt(5) == 0) text.append("titre:");
      text.append(switch (random.nextInt(4)) {
        case 0 -> '"' + phrase(random, 2 + random.nextInt(2)) + '"';
        case 1 -> List.of("fact*", "ch*", "l*", "20*").get(random.nextInt(4));
        default -> WORDS[random.nextInt(WORDS.length)];
      }).append(' ');
    }
    return text.toString();
  }

  // Modèle : la même recherche écrite de la façon la plus simple possible, en relisant tous les textes.

  private static int count(Document d, Query.Leaf leaf, int field) {
    var tokens = Analyzer.analyze(field == Segment.TITLE ? d.title() : d.body());
    if (leaf.prefix()) return (int) tokens.stream().filter(t -> t.term().startsWith(leaf.terms().getFirst())).count();
    var byPlace = tokens.stream().collect(Collectors.toMap(Analyzer.Token::position, Analyzer.Token::term));
    return (int) byPlace.keySet().stream().filter(p -> IntStream.range(0, leaf.terms().size()).allMatch(i -> leaf.terms().get(i).equals(byPlace.get(p + leaf.places().get(i))))).count();
  }

  private static boolean matches(Document d, Query.Leaf leaf) {
    return IntStream.range(0, Segment.FIELDS).anyMatch(f -> (leaf.field() < 0 || leaf.field() == f) && count(d, leaf, f) > 0);
  }

  private static boolean matches(Document d, Query query) {
    return query.groups().stream().allMatch(g -> g.stream().anyMatch(l -> matches(d, l))) && query.excluded().stream().noneMatch(l -> matches(d, l));
  }

  private static double score(Document d, Query query, Collection<Document> all) {
    double score = 0;
    for (var leaf : query.positive().toList()) {
      for (int f = 0; f < Segment.FIELDS; f++) {
        if (leaf.field() >= 0 && leaf.field() != f) continue;
        int field = f;
        int count = count(d, leaf, f);
        if (count == 0) continue;
        long frequency = all.stream().filter(o -> count(o, leaf, field) > 0).count();
        double average = Math.max(1, all.stream().mapToInt(o -> length(o, field)).average().orElse(0));
        double idf = Math.log(1 + (all.size() - frequency + 0.5) / (frequency + 0.5));
        score += (f == Segment.TITLE ? 3 : 1) * idf * count * 2.2 / (count + 1.2 * (0.25 + 0.75 * length(d, f) / average));
      }
    }
    return score;
  }

  private static int length(Document d, int field) {
    return Analyzer.analyze(field == Segment.TITLE ? d.title() : d.body()).size();
  }

  private static void compare(Index index, Map<Long, Document> model, Random random) {
    var query = Query.parse(randomQuery(random));
    var types = random.nextBoolean() ? Set.<Integer>of() : Set.of(random.nextInt(3));
    var collections = random.nextBoolean() ? Set.<Long>of() : Set.of(1L + random.nextInt(3));
    var years = random.nextInt(3) > 0 ? Set.<Integer>of() : Set.of(2022 + random.nextInt(4));
    var actual = new Searcher(index).search(new Searcher.Request(query, ALL, collections, types, years, Searcher.Sort.DATE, 0, 1000));
    Predicate<Document> base = d -> ALL.contains(d.collection()) && matches(d, query);
    Predicate<Document> inType = d -> types.isEmpty() || types.contains(d.type());
    Predicate<Document> inCollection = d -> collections.isEmpty() || collections.contains(d.collection());
    Predicate<Document> inYear = d -> years.isEmpty() || years.contains(year(d));
    assertThat(actual.hits().stream().map(Searcher.Hit::id)).as("%s", query).containsExactlyInAnyOrderElementsOf(model.values().stream().filter(base.and(inType).and(inCollection).and(inYear)).map(Document::id).toList());
    assertThat(actual.total()).isEqualTo(actual.hits().size());
    assertThat(actual.hits().stream().map(h -> model.get(h.id()).day())).isSortedAccordingTo(Comparator.reverseOrder());
    assertThat(actual.collections()).isEqualTo(totals(model, base.and(inType).and(inYear), Document::collection));
    assertThat(actual.types()).isEqualTo(totals(model, base.and(inCollection).and(inYear), Document::type));
    assertThat(actual.years()).isEqualTo(totals(model, base.and(inCollection).and(inType).and(d -> year(d) != 0), IndexTest::year));
  }

  private static int year(Document d) {
    return d.day() == Document.NO_DAY ? 0 : java.time.LocalDate.ofEpochDay(d.day()).getYear();
  }

  private static <K> Map<K, Integer> totals(Map<Long, Document> model, Predicate<Document> filter, java.util.function.Function<Document, K> key) {
    return model.values().stream().filter(filter).collect(Collectors.toMap(key, d -> 1, Integer::sum));
  }

  @Test
  void repondCommeUneLectureComplete() throws IOException {
    for (int seed = 0; seed < 40; seed++) {
      var random = new Random(seed);
      var at = folder.resolve("i" + seed);
      var index = Index.open(at);
      var model = new TreeMap<Long, Document>();
      for (int step = 0; step < 30; step++) {
        var added = Stream.generate(() -> random(random, random.nextInt(60))).limit(random.nextInt(8)).toList();
        var removed = random.longs(random.nextInt(5), 0, 60).boxed().filter(id -> added.stream().noneMatch(d -> d.id() == id)).toList();
        index.apply(added, removed);
        added.forEach(d -> model.put(d.id(), d));
        removed.forEach(model::remove);
        if (random.nextInt(5) == 0) index = Index.open(at);
        assertThat(index.size()).isEqualTo(model.size());
        for (int q = 0; q < 6; q++) compare(index, model, random);
      }
      assertThat(index.segments()).isLessThan(8);
    }
  }

  @Test
  void classeSelonLaFormule() throws IOException {
    var random = new Random(7);
    var documents = IntStream.range(0, 80).mapToObj(i -> random(random, i)).toList();
    var one = Index.open(folder.resolve("a"));
    one.apply(documents, List.of());
    // Le découpage en segments ne doit rien changer aux scores.
    var many = Index.open(folder.resolve("b"));
    for (int i = 0; i < 80; i += 20) many.apply(documents.subList(i, i + 20), List.of());
    assertThat(many.segments()).isEqualTo(4);
    for (int i = 0; i < 150; i++) {
      var text = randomQuery(random);
      var query = Query.parse(text);
      for (var index : List.of(one, many)) {
        var hits = search(index, text, Set.of(1L, 2L, 3L, 4L)).hits();
        for (var h : hits) assertThat(h.score()).as(text).isCloseTo(score(documents.get((int) h.id()), query, documents), within(1e-9));
        assertThat(hits.stream().map(Searcher.Hit::score)).isSortedAccordingTo(Comparator.reverseOrder());
      }
    }
  }

  @Test
  void comprendLesQuestions() throws IOException {
    var index = Index.open(folder);
    index.apply(List.of(
        document(1, "Bail du 3 rue Verte", "État des lieux d'entrée. Le loyer est de 640 euros, charges comprises."),
        document(2, "Facture d'eau", "Relevé du compteur. Montant de l'eau : 84,20 euros."),
        document(3, "Avenant au bail", "Le loyer passe à 655 euros. Les lieux restent en l'état."),
        document(4, "Porte-fenêtre", "Devis de remplacement, garage compris.")), List.of());
    assertThat(ids(index, "loyers")).containsExactlyInAnyOrder(1L, 3L);
    assertThat(ids(index, "\"état des lieux\"")).containsExactly(1L);
    assertThat(ids(index, "« prix de l'eau » OU \"montant de l'eau\"")).containsExactly(2L);
    assertThat(ids(index, "loyer -avenant")).containsExactly(1L);
    assertThat(ids(index, "-loyer")).containsExactlyInAnyOrder(2L, 4L);
    assertThat(ids(index, "titre:bail")).containsExactlyInAnyOrder(1L, 3L);
    assertThat(ids(index, "fact* OU garage")).containsExactlyInAnyOrder(2L, 4L);
    assertThat(ids(index, "porte-fenetre")).containsExactly(4L);
    assertThat(ids(index, "84,20")).containsExactly(2L);
    assertThat(ids(index, "20,84")).isEmpty();
    for (var odd : List.of("", " ", "\"", "- ", "-", "OU", "OU OU", "titre:", "le la", "*", "((", "\"«\"", "-\"", "titre:\"", "a* OU")) assertThat(Query.parse(odd).positive()).as(odd).isEmpty();
    assertThat(Query.parse("mot ".repeat(1000)).positive()).hasSize(Query.MAX_LEAVES);
  }

  @Test
  void suggereSansRienReveler() throws IOException {
    var index = Index.open(folder);
    index.apply(List.of(document(1, "Facturation", "Les Factures impayées"), new Document(2, 9, 0, 0, "Licenciement", "Projet confidentiel de licenciement")), List.of());
    var searcher = new Searcher(index);
    assertThat(searcher.correction(Analyzer.stem("facutres"), ALL)).isEqualTo("factures");
    assertThat(searcher.correction(Analyzer.stem("licenciemant"), ALL)).isNull();
    assertThat(searcher.correction(Analyzer.stem("licenciemant"), Set.of(9L))).isEqualTo("licenciement");
    assertThat(searcher.correction("zzzzzz", ALL)).isNull();
    assertThat(Searcher.distance("facutre", "facture", 2)).isEqualTo(1);
    assertThat(Searcher.distance("abc", "xyz", 1)).isEqualTo(2);
  }

  @Test
  void trouveLesDocumentsProches() throws IOException {
    var index = Index.open(folder);
    var garden = "tomates semis arrosage potager serre";
    index.apply(List.of(document(1, "Potager", garden), document(2, "Serre", "arrosage des tomates sous serre"), document(3, "Comptes", "bilan actif passif"), document(4, "Comptes 2", "bilan annuel passif")), List.of());
    assertThat(new Searcher(index).similar(1, "Potager", garden, ALL, 5)).extracting(Searcher.Hit::id).containsExactly(2L);
    assertThat(new Searcher(index).similar(1, "Potager", garden, Set.of(2L), 5)).isEmpty();
  }

  /** Coupe ou abîme chaque fichier à des endroits variés : l'index doit s'ouvrir juste, ou refuser, jamais répondre faux. */
  @Test
  void detecteToutFichierAbime() throws IOException {
    var index = Index.open(folder.resolve("sain"));
    var random = new Random(3);
    for (int i = 0; i < 3; i++) index.apply(List.of(random(random, i), random(random, 10 + i)), List.of());
    List<Path> files;
    try (var list = Files.list(folder.resolve("sain"))) {
      files = list.toList();
    }
    assertThat(files).hasSize(4);
    for (int i = 0; i < 300; i++) {
      var copy = folder.resolve("copie" + i);
      Files.createDirectories(copy);
      var victim = files.get(random.nextInt(files.size()));
      for (var file : files) {
        var bytes = Files.readAllBytes(file);
        if (file.equals(victim)) {
          if (random.nextBoolean()) bytes = java.util.Arrays.copyOf(bytes, random.nextInt(bytes.length));
          else bytes[random.nextInt(bytes.length)] ^= (byte) (1 << random.nextInt(8));
        }
        Files.write(copy.resolve(file.getFileName()), bytes);
      }
      assertThatThrownBy(() -> Index.open(copy)).isInstanceOf(CorruptIndexException.class);
    }
  }

  /** Un arrêt laisse des segments écrits mais pas encore cités : ils sont ignorés puis effacés. */
  @Test
  void oublieCeQuiNEtaitPasValide() throws IOException {
    var index = Index.open(folder);
    index.apply(List.of(document(1, "un", "un")), List.of());
    Segment.write(folder, 2, List.of(document(2, "deux", "deux")));
    Files.write(folder.resolve("segment-3"), new byte[] {1, 2, 3});
    Files.write(folder.resolve("manifeste.nouveau"), new byte[] {1});
    var again = Index.open(folder);
    assertThat(again.size()).isEqualTo(1);
    assertThat(again.id()).isEqualTo(index.id());
    try (var list = Files.list(folder)) {
      assertThat(list.map(p -> p.getFileName().toString())).containsExactlyInAnyOrder("manifeste", "segment-1");
    }
    again.apply(List.of(document(2, "deux", "deux")), List.of());
    assertThat(ids(Index.open(folder), "deux")).containsExactly(2L);
  }

  @Test
  void chercheSansAttendreNiVoirUneEcritureAMoitie() throws Exception {
    var index = Index.open(folder);
    index.apply(IntStream.range(0, 50).mapToObj(i -> document(i, "version0", "commun")).toList(), List.of());
    var stop = new AtomicBoolean();
    var problems = new ArrayList<String>();
    var readers = IntStream.range(0, 3).mapToObj(n -> Thread.ofPlatform().start(() -> {
      while (!stop.get()) {
        var searcher = new Searcher(index);
        var seen = new HashMap<String, Integer>();
        for (var q : List.of("commun", "version*")) seen.put(q, searcher.search(new Searcher.Request(Query.parse(q), ALL, Set.of(), Set.of(), Set.of(), Searcher.Sort.RELEVANCE, 0, 100)).total());
        if (!seen.values().stream().allMatch(v -> v == 50)) synchronized (problems) {
          problems.add(seen.toString());
        }
      }
    })).toList();
    for (int v = 1; v < 60; v++) {
      int version = v;
      index.apply(IntStream.range(0, 50).mapToObj(i -> document(i, "version" + version, "commun")).toList(), List.of());
    }
    stop.set(true);
    for (var r : readers) r.join();
    assertThat(problems).isEmpty();
    assertThat(ids(index, "version59")).hasSize(50);
  }
}
