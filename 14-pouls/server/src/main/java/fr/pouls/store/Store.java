package fr.pouls.store;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * La base de mesures. Les deux à trois dernières heures sont en mémoire et dans le journal ; le reste est dans des blocs
 * de deux heures, fondus en blocs d'un jour une fois la journée finie.
 */
public final class Store implements AutoCloseable {
  private static final Logger LOG = LoggerFactory.getLogger(Store.class);
  public static final long WINDOW = 2 * 3_600_000L, DAY = 86_400_000L;
  /** Une horloge déréglée ne doit pas pousser toute la base dans le futur. */
  private static final long AHEAD = 10 * 60_000L;
  private static final long MERGE_LIMIT = 1L << 30;

  public record Point(Labels labels, long t, double v) {}
  /** old : arrivées après une mesure plus récente de la même série, ou hors de la période acceptée. */
  public record Outcome(int added, int old) {}
  public record Found(Labels labels, List<Source> chunks) {
    public void read(long from, long to, Samples into) { for (var c : chunks) if (c.max() >= from && c.min() <= to) c.read(from, to, into); }
  }
  public record Stats(int series, long samples, long journal, long blocks, int files, long oldest, long added, long refused, int damaged) {}

  private static final class Series {
    final int id;
    final Labels labels;
    final ArrayList<Chunk> chunks = new ArrayList<>(2);
    long last = Long.MIN_VALUE;
    double lastValue;
    Series(int id, Labels labels) { this.id = id; this.labels = labels; }

    synchronized boolean append(long t, double v) {
      if (t <= last) return false;
      var chunk = chunks.isEmpty() ? null : chunks.getLast();
      // Un morceau n'est jamais à cheval sur deux blocs : il passera de la mémoire au disque sans être recompressé.
      if (chunk == null || chunk.count >= Chunk.FULL || Math.floorDiv(chunk.min, WINDOW) != Math.floorDiv(t, WINDOW)) chunks.add(chunk = new Chunk());
      chunk.append(t, v);
      last = t;
      lastValue = v;
      return true;
    }
    synchronized List<Block.Part> parts(long from, long to) {
      var out = new ArrayList<Block.Part>(chunks.size());
      for (var c : chunks) if (c.max >= from && c.min <= to) out.add(new Block.Part(c.min, c.max, c.toBytes()));
      return out;
    }
    synchronized boolean forget(long before) { chunks.removeIf(c -> c.max < before); return chunks.isEmpty(); }
  }

  private record Memory(long min, long max, byte[] bytes) implements Source {
    @Override public void read(long from, long to, Samples into) { Chunk.read(ByteBuffer.wrap(bytes), from, to, into); }
  }

  private final Path folder;
  private final Clock clock;
  private final long retention;
  private final FileLock lock;
  private final Object writing = new Object(), tidying = new Object();
  private final Buffer record = new Buffer();
  private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(r -> Thread.ofPlatform().daemon().name("rangement").unstarted(r));
  private volatile ConcurrentHashMap<Labels, Series> series = new ConcurrentHashMap<>();
  private volatile Index<Series> index = new Index<>();
  private volatile List<Block> blocks;
  private volatile long floor = Long.MIN_VALUE;
  private int nextId;
  private long newest = Long.MIN_VALUE, oldestInMemory = Long.MAX_VALUE;
  private volatile long added, refused;
  private volatile int damaged;
  private final Journal journal;

  public Store(Path folder, long retention, Clock clock) throws IOException {
    this.folder = folder;
    this.retention = retention;
    this.clock = clock;
    Files.createDirectories(folder);
    lock = lock(folder.resolve("verrou"));
    if (lock == null) throw new IOException("Un autre serveur utilise déjà " + folder);
    blocks = openBlocks();
    for (var b : blocks) floor = Math.max(floor, b.end);
    var known = new HashMap<Integer, Series>();
    journal = new Journal(folder.resolve("journal"), body -> replay(body, known));
    worker.scheduleWithFixedDelay(this::sync, 1, 1, TimeUnit.SECONDS);
    worker.scheduleWithFixedDelay(this::tidyQuietly, 1, 30, TimeUnit.SECONDS);
  }

  private static FileLock lock(Path path) throws IOException {
    var file = FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
    try {
      var lock = file.tryLock();
      if (lock != null) return lock;
    } catch (OverlappingFileLockException e) { /* pris dans ce même programme */ }
    file.close();
    return null;
  }

  private List<Block> openBlocks() throws IOException {
    var out = new ArrayList<Block>();
    try (var files = Files.list(folder)) {
      for (var f : files.toList()) {
        var name = f.getFileName().toString();
        if (name.startsWith("brouillon")) Files.delete(f);
        else if (name.endsWith(".bloc")) {
          try {
            out.add(new Block(f));
          } catch (IOException | RuntimeException e) {
            LOG.error("Bloc {} illisible, mis de côté : {}", name, e.toString());
            Files.move(f, folder.resolve(name + ".abime"));
          }
        }
        if (name.endsWith(".abime") || Files.exists(folder.resolve(name + ".abime"))) damaged++;
      }
    }
    // Arrêté juste après une fusion : le grand bloc est là, les petits n'ont plus lieu d'être.
    for (var b : List.copyOf(out)) if (out.stream().anyMatch(o -> o != b && o.start <= b.start && o.end >= b.end)) { out.remove(b); Files.delete(b.path); }
    out.sort((a, b) -> Long.compare(a.start, b.start));
    return List.copyOf(out);
  }

  // Écriture

  public Outcome append(Collection<Point> points) {
    long now = clock.millis(), latest = now + AHEAD, earliest = now - retention;
    int ok = 0, old = 0;
    synchronized (writing) {
      var fresh = new ArrayList<Series>();
      record.clear().u8(2);
      long first = now;
      record.i64(first);
      for (var p : points) {
        if (p.t > latest || p.t < earliest || p.t < floor) { old++; continue; }
        var s = series.get(p.labels);
        if (s == null) {
          s = new Series(nextId++, p.labels);
          fresh.add(s);
          series.put(p.labels, s);
        }
        if (!s.append(p.t, p.v)) {
          // La même mesure renvoyée après une réponse perdue n'est pas une erreur.
          if (p.t != s.last || Double.doubleToRawLongBits(p.v) != Double.doubleToRawLongBits(s.lastValue)) old++;
          continue;
        }
        newest = Math.max(newest, p.t);
        oldestInMemory = Math.min(oldestInMemory, p.t);
        record.var(s.id).signed(p.t - first).i64(Double.doubleToRawLongBits(p.v));
        ok++;
      }
      try {
        if (!fresh.isEmpty()) {
          var names = new Buffer().u8(1);
          for (var s : fresh) names.var(s.id).labels(s.labels);
          journal.write(names);
        }
        if (ok > 0) journal.write(record);
      } catch (IOException e) {
        throw new UncheckedIOException("Écriture impossible dans le journal : " + e.getMessage(), e);
      } finally {
        for (var s : fresh) index.add(s.labels, s);
      }
      added += ok;
      refused += old;
    }
    return new Outcome(ok, old);
  }

  private void replay(ByteBuffer in, Map<Integer, Series> known) {
    int kind = in.get();
    if (kind == 1) {
      while (in.hasRemaining()) {
        int id = (int) Buffer.var(in);
        var labels = Buffer.labels(in);
        known.put(id, series.computeIfAbsent(labels, l -> { var s = new Series(id, l); index.add(l, s); return s; }));
        nextId = Math.max(nextId, id + 1);
      }
    } else if (kind == 2) {
      long first = in.getLong();
      while (in.hasRemaining()) restore(known.get((int) Buffer.var(in)), first + Buffer.signed(in), Double.longBitsToDouble(in.getLong()));
    } else if (kind == 3) {
      while (in.hasRemaining()) {
        var s = known.get((int) Buffer.var(in));
        var samples = new Samples();
        Chunk.read(ByteBuffer.wrap(Buffer.raw(in, (int) Buffer.var(in))), Long.MIN_VALUE, Long.MAX_VALUE, samples);
        for (int i = 0; i < samples.size; i++) restore(s, samples.t[i], samples.v[i]);
      }
    }
  }

  private void restore(Series s, long t, double v) {
    if (s == null || t < floor || !s.append(t, v)) return;
    newest = Math.max(newest, t);
    oldestInMemory = Math.min(oldestInMemory, t);
  }

  private void sync() {
    try { journal.sync(); } catch (IOException e) { LOG.error("Le journal n'a pas pu être synchronisé", e); }
  }

  // Rangement

  private void tidyQuietly() {
    try { tidy(); } catch (IOException | RuntimeException e) { LOG.error("Rangement impossible, nouvel essai dans 30 secondes", e); }
  }

  /** Passe sur disque les périodes révolues, fond les petits blocs et supprime les trop vieux. */
  public void tidy() throws IOException {
    synchronized (tidying) {
      long start, latest;
      while (true) {
        synchronized (writing) { start = Math.floorDiv(oldestInMemory, WINDOW) * WINDOW; latest = newest; }
        // Une heure de marge laisse arriver les retardataires.
        if (oldestInMemory == Long.MAX_VALUE || latest < start + WINDOW + WINDOW / 2) break;
        flush(start, start + WINDOW);
      }
      merge();
      long limit = clock.millis() - retention;
      var expired = blocks.stream().filter(b -> b.end <= limit).toList();
      if (!expired.isEmpty()) {
        blocks = blocks.stream().filter(b -> b.end > limit).toList();
        for (var b : expired) Files.deleteIfExists(b.path);
      }
    }
  }

  private void flush(long start, long end) throws IOException {
    // À partir d'ici, plus rien n'entre dans cette période : ses morceaux sont définitifs.
    synchronized (writing) { floor = Math.max(floor, end); }
    var sorted = new TreeMap<>(series);
    var block = Block.write(folder, start, end, sink -> { for (var s : sorted.values()) sink.series(s.labels, s.parts(start, end - 1)); });
    var list = new ArrayList<>(blocks);
    list.add(block);
    list.sort((a, b) -> Long.compare(a.start, b.start));
    blocks = List.copyOf(list);
    synchronized (writing) {
      var kept = new ConcurrentHashMap<Labels, Series>();
      var keptIndex = new Index<Series>();
      long oldest = Long.MAX_VALUE;
      for (var s : series.values()) {
        if (s.forget(end)) continue;
        kept.put(s.labels, s);
        keptIndex.add(s.labels, s);
        oldest = Math.min(oldest, s.chunks.getFirst().min);
      }
      series = kept;
      index = keptIndex;
      oldestInMemory = oldest;
      journal.restart(out -> {
        var names = new Buffer();
        var data = new Buffer();
        for (var s : kept.values()) {
          if (names.size == 0) { names.u8(1); data.u8(3); }
          names.var(s.id).labels(s.labels);
          for (var p : s.parts(Long.MIN_VALUE, Long.MAX_VALUE)) data.var(s.id).var(p.bytes().length).raw(p.bytes());
          if (data.size > 1 << 20) { out.write(names); out.write(data); names.clear(); data.clear(); }
        }
        if (names.size > 0) { out.write(names); out.write(data); }
      });
    }
    LOG.info("Bloc {} écrit : {} séries, {} mesures, {} octets", block.path.getFileName(), block.index.size(), block.samples, block.size);
  }

  private void merge() throws IOException {
    var days = new TreeMap<Long, List<Block>>();
    for (var b : blocks) if (b.end - b.start < DAY) days.computeIfAbsent(Math.floorDiv(b.start, DAY) * DAY, d -> new ArrayList<>()).add(b);
    for (var e : days.entrySet()) {
      long day = e.getKey();
      var parts = e.getValue();
      if (floor < day + DAY || parts.size() < 2 || parts.stream().mapToLong(b -> b.size).sum() > MERGE_LIMIT) continue;
      var whole = Block.merge(folder, day, day + DAY, parts);
      var list = new ArrayList<>(blocks);
      list.removeAll(parts);
      list.add(whole);
      list.sort((a, b) -> Long.compare(a.start, b.start));
      blocks = List.copyOf(list);
      for (var b : parts) Files.delete(b.path);
    }
  }

  // Lecture

  public List<Found> find(List<Matcher> matchers, long from, long to) {
    var found = new TreeMap<Labels, List<Source>>();
    // La mémoire avant les blocs : dans l'autre sens, un rangement au même instant cacherait deux heures.
    var recent = new ArrayList<Found>();
    for (var s : index.find(matchers)) {
      var parts = s.parts(from, to);
      if (!parts.isEmpty()) recent.add(new Found(s.labels, parts.stream().map(p -> (Source) new Memory(p.min(), p.max(), p.bytes())).toList()));
    }
    for (var b : blocks) {
      if (b.start > to || b.end <= from) continue;
      for (var s : b.index.find(matchers)) for (var c : s.chunks()) if (c.max() >= from && c.min() <= to) found.computeIfAbsent(s.labels(), l -> new ArrayList<>()).add(c);
    }
    for (var r : recent) found.computeIfAbsent(r.labels, l -> new ArrayList<>()).addAll(r.chunks);
    var out = new ArrayList<Found>(found.size());
    found.forEach((labels, chunks) -> out.add(new Found(labels, chunks)));
    return out;
  }

  public Set<String> labelNames(long from, long to) {
    var out = new TreeSet<String>();
    index.names(out);
    for (var b : blocks) if (b.start <= to && b.end > from) b.index.names(out);
    return out;
  }
  public Set<String> labelValues(String label, long from, long to) {
    var out = new TreeSet<String>();
    index.values(label, out);
    for (var b : blocks) if (b.start <= to && b.end > from) b.index.values(label, out);
    return out;
  }

  public Stats stats() {
    long inMemory = 0, oldest = Long.MAX_VALUE, size = 0, stored = 0, wal;
    for (var s : series.values()) synchronized (s) { for (var c : s.chunks) { inMemory += c.count; oldest = Math.min(oldest, c.min); } }
    var list = blocks;
    for (var b : list) { size += b.size; stored += b.samples; oldest = Math.min(oldest, b.start); }
    try { wal = journal.size(); } catch (IOException | UncheckedIOException e) { wal = 0; }
    return new Stats(series.size(), inMemory + stored, wal, size, list.size(), oldest == Long.MAX_VALUE ? 0 : oldest, added, refused, damaged);
  }

  @Override public void close() throws IOException {
    worker.shutdown();
    try { worker.awaitTermination(20, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    synchronized (writing) { journal.close(); }
    lock.release();
    lock.channel().close();
  }
}
