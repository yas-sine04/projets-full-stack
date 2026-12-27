package fr.pouls.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import fr.pouls.TestClock;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StoreTest {
  @TempDir Path folder;
  // Minuit pile, pour que les blocs tombent sur des heures connues.
  private final TestClock clock = new TestClock(1_767_225_600_000L);
  private static final long MINUTE = 60_000, HOUR = 60 * MINUTE;

  private Store open() throws IOException { return new Store(folder, 10 * Store.DAY, clock); }
  private static Store.Point point(String name, long t, double v) { return new Store.Point(Labels.of("__name__", name, "a", "b"), t, v); }
  private static final List<Matcher> ALL = List.of(Matcher.of("a", Matcher.Op.EQUAL, "b"));

  private static Map<String, List<Double>> read(Store store) {
    var out = new TreeMap<String, List<Double>>();
    for (var f : store.find(ALL, 0, Long.MAX_VALUE)) {
      var s = new Samples();
      f.read(0, Long.MAX_VALUE, s);
      var list = new ArrayList<Double>();
      for (int i = 0; i < s.size; i++) list.add(s.v[i]);
      out.put(f.labels().name(), list);
    }
    return out;
  }

  /** Une mesure par minute, dont la valeur est le numéro de la minute. */
  private void fill(Store store, int from, int to) {
    for (int i = from; i < to; i++) {
      clock.set(1_767_225_600_000L + i * MINUTE);
      assertThat(store.append(List.of(point("x", clock.millis(), i), point("y", clock.millis(), -i))).old()).isZero();
    }
  }
  private static List<Double> numbers(int from, int to, int sign) { var l = new ArrayList<Double>(); for (int i = from; i < to; i++) l.add((double) (sign * i) + 0.0); return l; }
  private static void check(Store store, int from, int to) {
    var got = read(store);
    assertThat(got.get("x")).isEqualTo(numbers(from, to, 1));
    assertThat(got.get("y").stream().map(v -> v + 0.0).toList()).isEqualTo(numbers(from, to, -1));
  }
  private List<String> files(String pattern) throws IOException { try (var all = Files.list(folder)) { return all.map(f -> f.getFileName().toString()).filter(n -> n.matches(pattern)).sorted().toList(); } }

  @Test void compressesWithoutLosingABit() {
    var random = new Random(3);
    for (int round = 0; round < 500; round++) {
      var chunk = new Chunk();
      var expected = new Samples();
      long t = random.nextLong(1L << 41);
      double v = random.nextGaussian();
      for (int i = 0, n = 1 + random.nextInt(Chunk.FULL); i < n; i++) {
        t += switch (random.nextInt(6)) { case 0 -> 1 + random.nextInt(100_000); case 1 -> 1 + random.nextLong(1L << 38); case 2 -> 15_000 + random.nextInt(9); default -> 15_000; };
        v = switch (random.nextInt(8)) { case 0 -> Double.longBitsToDouble(random.nextLong()); case 1 -> Double.NaN; case 2 -> Double.NEGATIVE_INFINITY; case 3 -> Samples.STALE; case 4 -> v; case 5 -> -0.0; default -> random.nextInt(1000) / 10.0; };
        chunk.append(t, v);
        expected.add(t, v);
      }
      var got = new Samples();
      Chunk.read(ByteBuffer.wrap(chunk.toBytes()), Long.MIN_VALUE, Long.MAX_VALUE, got);
      assertThat(got.size).isEqualTo(expected.size);
      for (int i = 0; i < got.size; i++) {
        assertThat(got.t[i]).isEqualTo(expected.t[i]);
        assertThat(Double.doubleToRawLongBits(got.v[i])).isEqualTo(Double.doubleToRawLongBits(expected.v[i]));
      }
    }
  }

  @Test void keepsEverythingAcrossBlocksMergesAndRestarts() throws IOException {
    int day = 24 * 60;
    try (var store = open()) {
      fill(store, 0, 9 * 60);
      store.tidy();
      assertThat(files(".*bloc")).hasSize(3);
      check(store, 0, 9 * 60);
    }
    try (var store = open()) {
      check(store, 0, 9 * 60);
      fill(store, 9 * 60, day + 5 * 60);
      store.tidy();
      // La journée finie tient dans un seul bloc, les deux heures suivantes dans un autre.
      assertThat(files(".*bloc")).hasSize(2);
      check(store, 0, day + 5 * 60);
      assertThat(store.stats().samples()).isEqualTo(2L * (day + 5 * 60));
    }
    try (var store = open()) {
      check(store, 0, day + 5 * 60);
      clock.advance(10 * Store.DAY - 4 * HOUR);
      store.tidy();
      // La première journée a plus de dix jours : elle s'en va d'un bloc.
      assertThat(read(store).get("x").getFirst()).isEqualTo(day);
    }
  }

  @Test void survivesACutAtAnyByte() throws IOException {
    try (var store = open()) { fill(store, 0, 40); }
    var journal = folder.resolve("journal");
    Path file;
    try (var all = Files.list(journal)) { file = all.filter(f -> { try { return Files.size(f) > 0; } catch (IOException e) { return false; } }).findFirst().orElseThrow(); }
    var whole = Files.readAllBytes(file);
    int before = 0;
    for (int cut = 0; cut <= whole.length; cut += 7) {
      try (var all = Files.list(journal)) { for (var f : all.toList()) Files.delete(f); }
      Files.write(file, java.util.Arrays.copyOf(whole, cut));
      try (var store = open()) {
        int n = read(store).getOrDefault("x", List.of()).size();
        // Un préfixe exact, jamais plus court quand le fichier est plus long.
        if (n > 0) assertThat(read(store).get("x")).isEqualTo(numbers(0, n, 1));
        assertThat(n).isGreaterThanOrEqualTo(before);
        before = n;
        assertThat(store.append(List.of(point("x", clock.millis() + 1, 9))).added()).isEqualTo(1);
      }
    }
    assertThat(before).isGreaterThanOrEqualTo(39);
  }

  @Test void recoversFromACrashBetweenBlockAndJournal() throws IOException {
    try (var store = open()) { fill(store, 0, 4 * 60); }
    var saved = folder.resolveSibling("journal-avant");
    copy(folder.resolve("journal"), saved);
    try (var store = open()) { store.tidy(); }
    assertThat(files(".*bloc")).hasSize(1);
    // Le bloc est écrit, mais le journal contient encore ses mesures : comme si on avait débranché entre les deux.
    copy(saved, folder.resolve("journal"));
    Files.writeString(folder.resolve("brouillon-123"), "à moitié écrit");
    try (var store = open()) { check(store, 0, 4 * 60); }
    assertThat(files("brouillon.*")).isEmpty();
  }

  private static void copy(Path from, Path to) throws IOException {
    Files.createDirectories(to);
    try (var all = Files.list(to)) { for (var f : all.toList()) Files.delete(f); }
    try (var all = Files.list(from)) { for (var f : all.toList()) Files.copy(f, to.resolve(f.getFileName())); }
  }

  @Test void aDamagedBlockCostsOnlyItself() throws IOException {
    try (var store = open()) { fill(store, 0, 6 * 60); store.tidy(); }
    var blocks = files(".*bloc");
    assertThat(blocks).hasSizeGreaterThanOrEqualTo(2);
    // Un octet de données abîmé : un seul morceau est perdu. L'index abîmé : le bloc est mis de côté.
    flip(folder.resolve(blocks.get(0)), 40);
    flip(folder.resolve(blocks.get(1)), Files.size(folder.resolve(blocks.get(1))) - 30);
    try (var store = open()) {
      assertThat(files(".*abime")).hasSize(1);
      assertThat(store.stats().damaged()).isEqualTo(1);
      var got = read(store);
      assertThat(got.get("x").size() + got.get("y").size()).isBetween(2 * 4 * 60 - 120, 2 * 4 * 60 - 1);
      assertThat(got.get("x").getLast()).isEqualTo(6 * 60 - 1);
    }
  }
  private static void flip(Path file, long at) throws IOException {
    try (var f = java.nio.channels.FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
      var b = ByteBuffer.allocate(1);
      f.read(b, at);
      b.put(0, (byte) (b.get(0) ^ 0x10)).rewind();
      f.write(b, at);
    }
  }

  @Test void refusesWhatWouldBreakTheOrder() throws IOException {
    try (var store = open()) {
      long now = clock.millis();
      assertThat(store.append(List.of(point("x", now, 1)))).isEqualTo(new Store.Outcome(1, 0));
      // Renvoyée telle quelle après une réponse perdue : ni erreur, ni doublon.
      assertThat(store.append(List.of(point("x", now, 1)))).isEqualTo(new Store.Outcome(0, 0));
      assertThat(store.append(List.of(point("x", now, 2)))).isEqualTo(new Store.Outcome(0, 1));
      assertThat(store.append(List.of(point("x", now - 1, 2)))).isEqualTo(new Store.Outcome(0, 1));
      assertThat(store.append(List.of(point("x", now + HOUR, 2)))).isEqualTo(new Store.Outcome(0, 1));
      assertThat(store.append(List.of(point("z", now - 11 * Store.DAY, 2)))).isEqualTo(new Store.Outcome(0, 1));
      assertThat(read(store)).isEqualTo(Map.of("x", List.of(1.0)));
      assertThatThrownBy(this::open).hasMessageContaining("Un autre serveur");
    }
  }

  @Test void readersNeverMissAnythingWhileTidying() throws Exception {
    try (var store = open()) {
      fill(store, 0, 60);
      var stop = new AtomicBoolean();
      var problem = new AtomicReference<String>();
      var reader = Thread.startVirtualThread(() -> {
        int before = 0;
        while (!stop.get() && problem.get() == null) {
          var x = read(store).get("x");
          if (!x.equals(numbers(0, x.size(), 1)) || x.size() < before) problem.set("trou après " + before);
          before = x.size();
        }
      });
      for (int hour = 1; hour < 60; hour++) { fill(store, hour * 60, (hour + 1) * 60); store.tidy(); }
      stop.set(true);
      reader.join();
      assertThat(problem.get()).isNull();
      check(store, 0, 60 * 60);
    }
  }

  @Test void indexAgreesWithACompleteScan() {
    var random = new Random(5);
    var index = new Index<Labels>();
    var all = new ArrayList<Labels>();
    for (int i = 0; i < 400; i++) {
      var l = Labels.of("__name__", "m" + random.nextInt(4), "a", random.nextInt(3) == 0 ? "" : "v" + random.nextInt(5), "n", Integer.toString(i));
      all.add(l);
      index.add(l, l);
    }
    var values = List.of("", "v1", "v2|v3", ".*", ".+", "v[0-9]", "(v1)?", "rien");
    for (int i = 0; i < 2000; i++) {
      var matchers = new ArrayList<Matcher>();
      for (int k = 0; k < 1 + random.nextInt(3); k++) matchers.add(Matcher.of(List.of("__name__", "a", "absente").get(random.nextInt(3)), Matcher.Op.values()[random.nextInt(4)], random.nextInt(4) == 0 ? "m1" : values.get(random.nextInt(values.size()))));
      assertThat(index.find(matchers)).as("%s", matchers).containsExactlyInAnyOrderElementsOf(all.stream().filter(l -> matchers.stream().allMatch(m -> m.matches(l.get(m.label())))).toList());
    }
  }
}
