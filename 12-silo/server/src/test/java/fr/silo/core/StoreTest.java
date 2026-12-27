package fr.silo.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import fr.silo.core.Change.Rule;
import fr.silo.core.Change.Version;
import fr.silo.core.Change.Versioning;
import fr.silo.core.Store.About;
import fr.silo.core.Store.Condition;
import fr.silo.core.Store.Target;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class StoreTest {
  @TempDir Path folder;
  private List<Path> disks;
  private Store store;

  @BeforeEach
  void start() throws IOException {
    disks = IntStream.range(0, 6).mapToObj(i -> folder.resolve("disque" + i)).toList();
    store = new Store(disks, 2, 0, 20_000);
    store.createBucket("bac");
  }

  @AfterEach
  void stop() throws IOException { store.close(); }

  private void restart() throws IOException {
    store.close();
    store = new Store(disks, 2, 0, 20_000);
  }

  private void put(String key, byte[] content) throws IOException { put(store, key, content); }

  private static void put(Store store, String key, byte[] content) throws IOException {
    store.put("bac", key, store.blobs.write(new ByteArrayInputStream(content), (b, n) -> {}), new About("e", Map.of(), Map.of(), null), Condition.NONE);
  }

  private byte[] get(String key) throws IOException { return get(key, null); }

  private byte[] get(String key, String id) throws IOException {
    Version v = store.hold("bac", key, id);
    try {
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      store.read(v, 0, v.size(), out);
      return out.toByteArray();
    } finally {
      store.release(v);
    }
  }

  static void until(BooleanSupplier done) throws InterruptedException {
    for (long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30); !done.getAsBoolean(); Thread.sleep(10)) if (System.nanoTime() > end) throw new AssertionError("Trop long");
  }

  private void healthy() throws InterruptedException { settled(List.of()); }

  /** Attend que tous les disques, sauf ceux qui sont retirés, aient retrouvé tout leur contenu. */
  private void settled(List<Integer> out) throws InterruptedException {
    until(() -> store.layout.disks.stream().allMatch(d -> out.contains(d.slot) || d.online() && d.complete && store.journal.trusts(d)) && !store.caretaker.busy());
  }

  private static byte[] random(Random random, int size) {
    byte[] bytes = new byte[size];
    random.nextBytes(bytes);
    return bytes;
  }

  private void unplug(int i) throws IOException { Files.move(disks.get(i), folder.resolve("retire" + i)); }
  private void replug(int i) throws IOException { Files.move(folder.resolve("retire" + i), disks.get(i)); }

  private static void erase(Path disk) throws IOException {
    Path root = disk.resolveSibling("jete-" + System.nanoTime());
    Files.move(disk, root);
    try (Stream<Path> files = Files.walk(root)) { for (Path p : files.sorted(Collections.reverseOrder()).toList()) Files.delete(p); }
  }

  private List<Path> shards(int disk) throws IOException {
    try (Stream<Path> files = Files.walk(disks.get(disk).resolve("data"))) { return files.filter(Files::isRegularFile).toList(); }
  }

  /** Des actions au hasard, avec des disques qu'on arrache, qu'on vide et qu'on abîme : jamais plus de deux à la fois. */
  @ParameterizedTest
  @ValueSource(ints = {1, 2, 3, 4, 5, 6, 7, 8})
  void neverLosesAnythingWithTwoBadDisks(int seed) throws Exception {
    Random random = new Random(seed);
    int[] sizes = {0, 1, 3, 1000, 70_000, Blobs.STRIPE - 1, Blobs.STRIPE, Blobs.STRIPE + 1, 2_500_000};
    Map<String, byte[]> model = new TreeMap<>();
    List<Integer> out = new ArrayList<>();
    for (int n = 0; n < 250; n++) {
      String key = "clé/" + random.nextInt(25);
      switch (random.nextInt(14)) {
        case 0, 1, 2, 3 -> { byte[] c = random(random, sizes[random.nextInt(sizes.length)]); put(key, c); model.put(key, c); }
        case 4 -> { store.delete("bac", List.of(new Target(key, null))); model.remove(key); }
        case 5 -> {
          String from = "clé/" + random.nextInt(25);
          if (model.containsKey(from)) { store.copy("bac", from, store.find("bac", from, null), "bac", key, null, null, Condition.NONE); model.put(key, model.get(from)); }
        }
        case 6 -> { if (out.size() < 2) { int d = random.nextInt(6); if (!out.contains(d)) { settled(out); unplug(d); out.add(d); } } }
        case 7 -> { if (!out.isEmpty()) { replug(out.removeFirst()); settled(out); } }
        case 8 -> {
          // Remplacement par un disque neuf.
          if (out.isEmpty()) {
            healthy();
            int d = random.nextInt(6);
            erase(disks.get(d));
            Files.createDirectory(disks.get(d));
            until(() -> store.layout.disks.get(d).state() == Disk.State.BLANK);
            store.caretaker.adopt(d);
          }
        }
        case 9 -> {
          if (out.isEmpty()) {
            healthy();
            // Les effacements se font à part : seuls les contenus encore utiles sont abîmés.
            for (int d = 0; d < 2; d++) for (Path p : shards(d)) {
              if (!store.catalog.uses(p.getFileName().toString())) continue;
              try (RandomAccessFile f = new RandomAccessFile(p.toFile(), "rw")) {
                if (random.nextInt(4) == 0) f.setLength(random.nextLong(f.length()));
                else { long at = random.nextLong(f.length()); f.seek(at); int b = f.read(); f.seek(at); f.write(b ^ 0x10); }
              }
            }
            if (random.nextBoolean()) { store.caretaker.askPass(true); }
            else for (var e : model.entrySet()) assertThat(get(e.getKey())).isEqualTo(e.getValue());
            store.caretaker.askPass(true);
            healthy();
          }
        }
        case 10 -> { if (random.nextInt(3) == 0) { restart(); settled(out); } }
        default -> { if (model.containsKey(key)) assertThat(get(key)).isEqualTo(model.get(key)); else assertThatThrownBy(() -> get(key)).isInstanceOf(Refused.class); }
      }
    }
    for (int d : out) replug(d);
    healthy();
    restart();
    healthy();
    assertThat(store.list("bac", "", "", null, null, 1000, false).entries().stream().map(Store.Entry::key).toList()).isEqualTo(new ArrayList<>(model.keySet()).stream().sorted(Catalog.BYTES).toList());
    for (var e : model.entrySet()) assertThat(get(e.getKey())).as(e.getKey()).isEqualTo(e.getValue());
    assertThat(store.caretaker.lostObjects()).isEmpty();
    // Chaque disque a exactement un morceau par contenu : rien ne manque, rien ne traîne.
    store.caretaker.askPass(true);
    healthy();
    for (int d = 0; d < 6; d++) { int disk = d; until(() -> { try { return shards(disk).size() == store.catalog.blobCount(); } catch (IOException e) { return false; } }); }
  }

  @Test
  void stopsWritingButStillReadsWithoutAMajority() throws Exception {
    put("a", new byte[10]);
    healthy();
    for (int i = 0; i < 2; i++) unplug(i);
    put("b", new byte[20]);
    assertThat(get("a")).hasSize(10);
    unplug(2);
    assertThatThrownBy(() -> put("c", new byte[30])).isInstanceOf(Unavailable.class);
    assertThatThrownBy(() -> get("a")).isInstanceOf(Unavailable.class);
    for (int i = 0; i < 3; i++) replug(i);
    healthy();
    put("c", new byte[30]);
    restart();
    assertThat(List.of(get("a").length, get("b").length, get("c").length)).containsExactly(10, 20, 30);
  }

  /** Une ligne restée sur trop peu de disques ne doit jamais reparaître après d'autres écritures. */
  @Test
  void forgetsWhatWasNeverConfirmed() throws Exception {
    put("a", new byte[1]);
    healthy();
    store.close();
    // Le disque 0 seul garde une ligne de plus, comme après une coupure au pire moment.
    Path journal;
    try (Stream<Path> files = Files.list(disks.get(0).resolve("meta"))) { journal = files.filter(p -> p.getFileName().toString().startsWith("journal")).max(Path::compareTo).orElseThrow(); }
    String last = Files.readAllLines(journal).getLast();
    String[] parts = last.split(" ", 4);
    String body = parts[1] + " " + (Long.parseLong(parts[2]) + 1) + " [{\"t\":\"bucket\",\"name\":\"fantome\",\"created\":1,\"versioning\":\"OFF\"}]";
    java.util.zip.CRC32C crc = new java.util.zip.CRC32C();
    crc.update(body.getBytes());
    Files.writeString(journal, "%08x %s\n".formatted(crc.getValue(), body), java.nio.file.StandardOpenOption.APPEND);
    unplug(0);
    store = new Store(disks, 2, 0, 20_000);
    put("b", new byte[2]);
    replug(0);
    healthy();
    restart();
    assertThat(store.catalog.buckets).containsOnlyKeys("bac");
    assertThat(get("b")).hasSize(2);
  }

  /** Écritures simultanées pendant des instantanés : après relecture, le catalogue est exactement le même. */
  @Test
  void rereadsExactlyWhatWasConfirmed() throws Exception {
    store.configure("bac", Versioning.ENABLED, null);
    Map<String, Integer> last = new ConcurrentHashMap<>();
    try (var pool = Executors.newFixedThreadPool(16)) {
      for (int t = 0; t < 16; t++) {
        int id = t;
        pool.submit(() -> {
          Random random = new Random(id);
          for (int n = 1; n <= 60; n++) {
            String key = id + "/" + random.nextInt(8);
            put(store, key, new byte[n]);
            last.put(key, n);
            if (n % 10 == 0) { store.delete("bac", List.of(new Target(key, null))); last.remove(key); }
          }
          return null;
        });
      }
    }
    List<Change> before = new ArrayList<>(), after = new ArrayList<>();
    store.catalog.dump(before::add);
    long bytes = store.bucket("bac").bytes.get(), count = store.bucket("bac").count.get();
    restart();
    store.catalog.dump(after::add);
    assertThat(after).isEqualTo(before);
    assertThat(store.bucket("bac").bytes.get()).isEqualTo(bytes);
    assertThat(store.bucket("bac").count.get()).isEqualTo(count).isEqualTo(last.size());
    for (var e : last.entrySet()) assertThat(get(e.getKey())).hasSize(e.getValue());
  }

  @Test
  void onlyOneOfManyRivalsCreatesTheObject() throws Exception {
    var wins = new java.util.concurrent.atomic.AtomicInteger();
    try (var pool = Executors.newFixedThreadPool(20)) {
      for (int t = 0; t < 20; t++) pool.submit(() -> {
        try {
          store.put("bac", "unique", store.blobs.write(new ByteArrayInputStream(new byte[5]), (b, n) -> {}), new About("e", null, null, null), new Condition(true, null));
          wins.incrementAndGet();
        } catch (Refused e) {
          assertThat(e.status).isEqualTo(412);
        }
        return null;
      });
    }
    assertThat(wins).hasValue(1);
  }

  @Test
  void aReadGoesOnAfterTheObjectIsDeleted() throws Exception {
    byte[] content = random(new Random(3), 3_000_000);
    put("long", content);
    Version v = store.hold("bac", "long", null);
    store.delete("bac", List.of(new Target("long", null)));
    Thread.sleep(100);
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    store.read(v, 1_048_570, 1_100_000, out);
    assertThat(out.toByteArray()).isEqualTo(java.util.Arrays.copyOfRange(content, 1_048_570, 2_148_570));
    store.release(v);
    until(() -> { try { return shards(0).isEmpty(); } catch (IOException e) { return false; } });
  }

  @Test
  void expiresWhatTheRulesSay() throws Exception {
    long day = 86_400_000L;
    store.configure("bac", Versioning.ENABLED, List.of(new Rule("r", "journaux/", true, 10, 5, 2, false)));
    put("journaux/a", new byte[1]);
    put("autres/a", new byte[1]);
    String upload = store.startUpload("bac", "journaux/b", null, null, null, false);
    long now = System.currentTimeMillis();
    store.caretaker.expire(now + 3 * day);
    assertThatThrownBy(() -> store.upload("bac", "journaux/b", upload)).isInstanceOf(Refused.class);
    assertThat(store.find("bac", "journaux/a", null).marker()).isFalse();
    store.caretaker.expire(now + 11 * day);
    assertThat(store.bucket("bac").objects.get("journaux/a")).hasSize(2).first().matches(Version::marker);
    store.caretaker.expire(now + 17 * day);
    assertThat(store.bucket("bac").objects.get("journaux/a")).hasSize(1);
    assertThat(store.find("bac", "autres/a", null).marker()).isFalse();
  }

  /** Comparée à une liste naïve, page par page, avec des clés où l'ordre des caractères piège. */
  @Test
  void listsLikeANaiveList() throws Exception {
    String[] pieces = {"a", "b", "/", "é", "\uFF5E", "😀", "a/", "\uDBFF\uDFFF"};
    Random random = new Random(4);
    TreeMap<String, Integer> all = new TreeMap<>(Catalog.BYTES);
    for (int n = 0; n < 150; n++) {
      StringBuilder key = new StringBuilder();
      for (int i = random.nextInt(4); i >= 0; i--) key.append(pieces[random.nextInt(pieces.length)]);
      put(key.toString(), new byte[0]);
      all.put(key.toString(), 1);
    }
    for (String prefix : new String[] {"", "a", "a/", "😀", "zz"}) for (String delimiter : new String[] {"", "/", "a/"}) for (int max : new int[] {1, 2, 7, 1000}) {
      List<String> expected = all.keySet().stream().filter(k -> k.startsWith(prefix)).map(k -> {
        int cut = delimiter.isEmpty() ? -1 : k.indexOf(delimiter, prefix.length());
        return cut < 0 ? k : k.substring(0, cut + delimiter.length()) + "*";
      }).distinct().toList();
      List<String> found = new ArrayList<>();
      String after = null;
      do {
        Store.Page page = store.list("bac", prefix, delimiter, after, null, max, false);
        assertThat(page.entries().size()).isLessThanOrEqualTo(max);
        page.entries().forEach(e -> found.add(e.version() == null ? e.key() + "*" : e.key()));
        after = page.next();
      } while (after != null);
      assertThat(found).as("%s %s %d", prefix, delimiter, max).isEqualTo(expected);
    }
  }

  @Test
  void readsEverythingAgainEveryWeekWhateverTheRestarts() throws Exception {
    put("a", new byte[5000]);
    long start = System.currentTimeMillis(), day = 24 * 3600_000L;
    until(() -> !store.caretaker.busy());
    store.caretaker.deepIfDue(start);
    until(() -> store.caretaker.lastDeep() >= start);
    restart();
    long done = store.caretaker.lastDeep();
    assertThat(done).isGreaterThanOrEqualTo(start);
    until(() -> !store.caretaker.busy());
    store.caretaker.deepIfDue(done + 6 * day);
    assertThat(store.caretaker.busy()).isFalse();
    store.caretaker.deepIfDue(done + 7 * day);
    assertThat(store.caretaker.busy()).isTrue();
  }
}
