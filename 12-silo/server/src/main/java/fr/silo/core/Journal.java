package fr.silo.core;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.ObjectWriter;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Stream;
import java.util.zip.CRC32C;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * La mémoire durable du catalogue : un journal recopié sur chaque disque.
 *
 * <p>Une modification est confirmée quand une majorité de disques l'a sur sa surface, pas seulement dans son cache. Au
 * démarrage, la copie de référence est celle dont la dernière ligne porte la plus grande (époque, position) : comme
 * toute majorité en croise une autre, elle contient tout ce qui a été confirmé. L'époque augmente à chaque démarrage et
 * après chaque perte de majorité, pour qu'une ligne jamais confirmée ne puisse pas passer pour vraie plus tard.
 *
 * <p>Fichiers, sur chaque disque : « instantane-N » (tout l'état) puis « journal-N », « journal-N+1 »… (la suite).
 * Chaque ligne : somme de contrôle, époque, position, contenu en JSON.
 */
public final class Journal implements AutoCloseable {
  private static final Logger LOG = LoggerFactory.getLogger(Journal.class);
  static final ObjectMapper JSON = new ObjectMapper().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
  private static final TypeReference<List<Change>> CHANGES = new TypeReference<>() {};
  private static final ObjectWriter WRITER = JSON.writerFor(CHANGES);
  private static final ObjectReader READER = JSON.readerFor(CHANGES);
  private static final int BATCH = 512;

  /** Ce qu'une demande veut changer, et ce qu'il faut lui répondre. */
  public record Plan<T>(List<Change> changes, T answer) {}

  /** touches : clés concernées ; deux demandes sans clé commune peuvent partir ensemble. Vide : passe seule. */
  private record Request(Set<String> touches, Function<Catalog, Plan<?>> decide, CompletableFuture<Object> answer, java.util.concurrent.atomic.AtomicBoolean taken) {}

  private static final class Log {
    final FileChannel file;
    long end;
    /** Génération à partir de laquelle ce disque n'a rien manqué. */
    final long since;
    /** Compte pour la majorité : le disque a tout, instantané compris. */
    volatile boolean voting;

    Log(FileChannel file, long end, long since, boolean voting) { this.file = file; this.end = end; this.since = since; this.voting = voting; }
  }

  private final Layout layout;
  private final Catalog catalog;
  private final long compactAt;
  private final Map<Disk, Log> logs = new java.util.concurrent.ConcurrentHashMap<>();
  private final LinkedBlockingQueue<Request> queue = new LinkedBlockingQueue<>();
  private final ExecutorService snapshots = Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("instantané").factory());
  private final Thread thread = Thread.ofPlatform().daemon().name("journal").unstarted(this::run);
  // Les champs qui suivent n'appartiennent qu'au fil du journal une fois celui-ci lancé.
  private long epoch;
  private long position;
  private long generation;
  /** Époque et position au début de la génération en cours. */
  private long headEpoch;
  private long headPosition;
  private long grown;
  private volatile long snapshotSize;
  private volatile boolean compacting;
  private volatile boolean closed;

  /** Lit les disques et remet le catalogue dans son dernier état confirmé. */
  Journal(Layout layout, Catalog catalog, long compactAt) throws IOException {
    this.layout = layout;
    this.catalog = catalog;
    this.compactAt = compactAt;
    Map<Disk, Future<Scan>> reading = new HashMap<>();
    for (Disk d : layout.disks) if (d.online()) reading.put(d, d.submit(() -> scan(d.meta(), null)));
    Map<Disk, Scan> scans = new HashMap<>();
    for (var r : reading.entrySet()) {
      try {
        scans.put(r.getKey(), r.getValue().get());
      } catch (ExecutionException e) {
        r.getKey().failed(e.getCause());
      } catch (InterruptedException e) {
        throw new IOException(e);
      }
    }
    if (scans.size() < layout.majority) throw new IOException("Il faut " + layout.majority + " disques lisibles pour démarrer, et il n'y en a que " + scans.size());
    Scan best = scans.values().stream().max((a, b) -> a.epoch != b.epoch ? Long.compare(a.epoch, b.epoch) : Long.compare(a.position, b.position)).orElseThrow();
    Disk source = scans.entrySet().stream().filter(e -> e.getValue() == best).findFirst().orElseThrow().getKey();
    scan(source.meta(), catalog);
    epoch = best.epoch;
    position = best.position;
    generation = scans.values().stream().mapToLong(s -> s.generation).max().orElse(0);
    snapshotSize = best.snapshotSize;
    grown = best.grown;
    List<Disk> same = new ArrayList<>();
    for (var s : scans.entrySet()) {
      if (s.getValue().epoch != best.epoch || s.getValue().position != best.position) continue;
      s.getValue().trim();
      same.add(s.getKey());
    }
    // Les disques en retard sont repris à zéro, par le gardien, une fois le service ouvert. Sans majorité à jour, tous
    // le sont : la nouvelle époque ne peut s'inscrire nulle part avant.
    boolean enough = same.size() >= layout.majority;
    if (enough) rotate(same, true);
    epoch++;
    if (enough) commit(List.of(), List.of());
    LOG.info("Catalogue relu : {} compartiments, position {}, {} disques à jour", catalog.buckets.size(), position, same.size());
  }

  void start() { thread.start(); }

  // ---------------------------------------------------------------- demandes

  /** Décide d'après l'état confirmé, inscrit, puis rend la réponse une fois la modification à l'abri. */
  public <T> T change(Set<String> touches, Function<Catalog, Plan<T>> decide) {
    if (closed) throw new Unavailable("Le service s'arrête");
    Request request = new Request(touches, decide::apply, new CompletableFuture<>(), new java.util.concurrent.atomic.AtomicBoolean());
    queue.add(request);
    try {
      @SuppressWarnings("unchecked")
      T answer = (T) wait(request);
      return answer;
    } catch (ExecutionException e) {
      if (e.getCause() instanceof RuntimeException r) throw r;
      throw new IllegalStateException(e.getCause());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new Unavailable("Interrompu");
    }
  }

  /** Renonce après une minute, mais jamais au milieu d'une écriture : la réponse doit dire vrai. */
  private static Object wait(Request request) throws ExecutionException, InterruptedException {
    try {
      return request.answer.get(60, TimeUnit.SECONDS);
    } catch (java.util.concurrent.TimeoutException e) {
      if (request.taken.compareAndSet(false, true)) throw new Unavailable("Le journal ne répond pas");
      return request.answer.get();
    }
  }

  private void control(Runnable work) {
    change(Set.of(), c -> { work.run(); return new Plan<>(List.of(), null); });
  }

  public boolean writable() { return logs.values().stream().filter(l -> l.voting).count() >= layout.majority; }
  /** Le journal de ce disque est complet. */
  boolean trusts(Disk disk) { Log log = logs.get(disk); return log != null && log.voting; }
  boolean follows(Disk disk) { return logs.containsKey(disk); }

  private void run() {
    ArrayDeque<Request> waiting = new ArrayDeque<>();
    while (!closed) {
      try {
        if (waiting.isEmpty()) waiting.add(queue.take());
      } catch (InterruptedException e) {
        break;
      }
      queue.drainTo(waiting, BATCH - Math.min(BATCH, waiting.size()));
      step(waiting);
    }
    waiting.addAll(queue);
    waiting.forEach(r -> r.answer.completeExceptionally(new Unavailable("Le service s'arrête")));
  }

  /** Un tour : toutes les demandes indépendantes les unes des autres partagent la même écriture. */
  private void step(ArrayDeque<Request> waiting) {
    Set<String> touched = new HashSet<>();
    ArrayDeque<Request> later = new ArrayDeque<>();
    List<Request> batch = new ArrayList<>();
    List<Plan<?>> plans = new ArrayList<>();
    boolean alone = false;
    for (Request r; (r = waiting.poll()) != null; ) {
      boolean free = !alone && (r.touches.isEmpty() ? batch.isEmpty() && later.isEmpty() : r.touches.stream().noneMatch(touched::contains));
      // Une demande remise garde ses clés : celles qui la suivent ne la doublent pas.
      touched.addAll(r.touches);
      if (!free) { alone |= r.touches.isEmpty(); later.add(r); continue; }
      if (!r.taken.compareAndSet(false, true)) continue;
      alone = r.touches.isEmpty();
      try {
        Plan<?> plan = r.decide.apply(catalog);
        if (plan.changes.isEmpty()) { r.answer.complete(plan.answer); continue; }
        batch.add(r);
        plans.add(plan);
      } catch (Throwable e) {
        r.answer.completeExceptionally(e);
      }
    }
    waiting.addAll(later);
    if (batch.isEmpty()) return;
    try {
      if (!writable()) throw new Unavailable("Trop de disques manquent pour écrire");
      commit(plans, batch);
    } catch (Throwable e) {
      if (!(e instanceof Unavailable)) LOG.error("Journal", e);
      batch.forEach(r -> r.answer.completeExceptionally(e instanceof RuntimeException ? e : new IllegalStateException(e)));
    }
    if (grown > Math.max(compactAt, 2 * snapshotSize) && !compacting) compact();
  }

  /** Écrit les plans sur tous les disques, attend la majorité, applique, répond. */
  private void commit(List<Plan<?>> plans, List<Request> batch) throws IOException {
    ByteArrayOutputStream lines = new ByteArrayOutputStream();
    long next = position;
    if (plans.isEmpty()) lines.writeBytes(line(epoch, ++next, WRITER.writeValueAsBytes(List.of())));
    for (Plan<?> p : plans) lines.writeBytes(line(epoch, ++next, WRITER.writeValueAsBytes(p.changes)));
    byte[] bytes = lines.toByteArray();
    Map<Disk, Future<?>> work = new HashMap<>();
    logs.forEach((disk, log) -> work.put(disk, disk.submit(() -> {
      Disk.writeFully(log.file, ByteBuffer.wrap(bytes), log.end);
      log.end += bytes.length;
      log.file.force(false);
      return null;
    })));
    int kept = 0;
    for (var w : work.entrySet()) {
      Log log = logs.get(w.getKey());
      try {
        Disk.await(w.getValue());
        if (w.getKey().online() && log.voting) kept++;
        else if (!w.getKey().online()) leave(w.getKey());
      } catch (IOException e) {
        leave(w.getKey());
        w.getKey().failed(e);
      }
    }
    if (kept < layout.majority) {
      // Certains disques ont peut-être gardé la ligne. Nouvelle époque : elle ne comptera plus.
      epoch++;
      List.copyOf(logs.keySet()).forEach(this::leave);
      LOG.error("Majorité perdue : les écritures sont suspendues");
      throw new Unavailable("Trop de disques manquent pour écrire");
    }
    position = next;
    grown += bytes.length;
    for (int i = 0; i < plans.size(); i++) {
      catalog.apply(plans.get(i).changes);
      batch.get(i).answer.complete(plans.get(i).answer);
    }
  }

  private void leave(Disk disk) {
    Log log = logs.remove(disk);
    if (log != null) try { log.file.close(); } catch (IOException e) { /* Le disque est déjà écarté. */ }
  }

  private static byte[] line(long epoch, long position, byte[] content) {
    byte[] head = (epoch + " " + position + " ").getBytes(StandardCharsets.US_ASCII);
    CRC32C crc = new CRC32C();
    crc.update(head);
    crc.update(content);
    ByteBuffer line = ByteBuffer.allocate(9 + head.length + content.length + 1);
    line.put("%08x ".formatted(crc.getValue()).getBytes(StandardCharsets.US_ASCII)).put(head).put(content).put((byte) '\n');
    return line.array();
  }

  // ---------------------------------------------------------------- fichiers

  private static Path file(Disk disk, String kind, long generation) { return disk.meta().resolve(kind + "-%016d".formatted(generation)); }

  /** Commence un nouveau fichier de journal sur les disques suivis, plus ceux donnés. */
  private void rotate(Collection<Disk> added, boolean voting) {
    generation++;
    headEpoch = epoch;
    headPosition = position;
    byte[] head = line(epoch, position, "\"journal\"".getBytes(StandardCharsets.UTF_8));
    Set<Disk> all = new HashSet<>(logs.keySet());
    all.addAll(added);
    Map<Disk, Future<FileChannel>> work = new HashMap<>();
    for (Disk d : all) {
      work.put(d, d.submit(() -> {
        FileChannel f = FileChannel.open(file(d, "journal", generation), StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
        Disk.writeFully(f, ByteBuffer.wrap(head), 0);
        f.force(true);
        Disk.syncDirectory(d.meta());
        return f;
      }));
    }
    for (var w : work.entrySet()) {
      Log old = logs.get(w.getKey());
      boolean votes = old != null ? old.voting : voting;
      long since = old != null ? old.since : generation;
      leave(w.getKey());
      try {
        logs.put(w.getKey(), new Log(Disk.await(w.getValue()), head.length, since, votes));
      } catch (IOException e) {
        w.getKey().failed(e);
      }
    }
  }

  /** Oublie un disque qui s'est absenté : son fichier de journal ouvert n'est peut-être plus celui du dossier. */
  void detach(Disk disk) { control(() -> leave(disk)); }

  /** Remet à jour un disque resté absent. Rend la main une fois qu'il compte de nouveau. */
  void attach(Disk disk) throws IOException {
    long seen = Disk.await(disk.submit(() -> {
      Files.createDirectories(disk.meta());
      try (Stream<Path> files = Files.list(disk.meta())) {
        return files.map(p -> p.getFileName().toString()).filter(n -> n.matches("(journal|instantane)-\\d+")).mapToLong(n -> Long.parseLong(n.replaceAll("\\D", ""))).max().orElse(0);
      }
    }));
    control(() -> { generation = Math.max(generation, seen); rotate(List.of(disk), false); });
    finish(snapshots.submit(() -> { snapshot(List.of(disk)); return null; }));
  }

  private static void finish(Future<?> work) throws IOException {
    try {
      work.get();
    } catch (ExecutionException e) {
      throw e.getCause() instanceof IOException io ? io : new IOException(e.getCause());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IOException(e);
    }
  }

  private void compact() {
    compacting = true;
    grown = 0;
    rotate(List.of(), false);
    snapshots.submit(() -> {
      try {
        snapshot(List.copyOf(logs.keySet()));
      } catch (Throwable e) {
        LOG.warn("Instantané manqué, il sera refait : {}", e.toString());
      } finally {
        compacting = false;
      }
    });
  }

  /** Écrit tout l'état sur les disques, sans arrêter le service, puis efface ce qu'il remplace. */
  private void snapshot(List<Disk> targets) throws IOException {
    long[] base = new long[3];
    Set<Disk> followed = new HashSet<>();
    // L'instantané contiendra au moins tout ce qui précède la génération en cours, et le journal rejoue la suite.
    control(() -> {
      base[0] = headEpoch;
      base[1] = headPosition;
      base[2] = generation;
      for (Disk d : targets) if (logs.get(d) != null) followed.add(d);
    });
    Map<Disk, FileChannel> files = new HashMap<>();
    try {
      for (Disk d : followed) files.put(d, Disk.await(d.submit(() -> FileChannel.open(d.meta().resolve("instantane.tmp"), StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE))));
      long[] at = {0};
      ByteArrayOutputStream buffer = new ByteArrayOutputStream(1 << 20);
      buffer.writeBytes(line(base[0], base[1], "\"instantane\"".getBytes(StandardCharsets.UTF_8)));
      List<Change> group = new ArrayList<>();
      Runnable flush = () -> {
        try {
          if (!group.isEmpty()) buffer.writeBytes(line(base[0], base[1], WRITER.writeValueAsBytes(group)));
          group.clear();
          byte[] bytes = buffer.toByteArray();
          buffer.reset();
          pour(files, bytes, at[0]);
          at[0] += bytes.length;
        } catch (IOException e) {
          throw new UncheckedIOException(e);
        }
      };
      catalog.dump(c -> { group.add(c); if (group.size() == 1000) flush.run(); });
      flush.run();
      buffer.writeBytes(line(base[0], base[1], "\"fin\"".getBytes(StandardCharsets.UTF_8)));
      flush.run();
      snapshotSize = at[0];
      for (var f : files.entrySet()) {
        Disk d = f.getKey();
        try {
          Disk.await(d.submit(() -> {
            f.getValue().force(true);
            Files.move(d.meta().resolve("instantane.tmp"), file(d, "instantane", base[2]), StandardCopyOption.ATOMIC_MOVE);
            Disk.syncDirectory(d.meta());
            try (Stream<Path> old = Files.list(d.meta())) {
              for (Path p : old.toList()) if (number(p) < base[2]) Files.deleteIfExists(p);
            }
            return null;
          }));
        } catch (IOException e) {
          d.failed(e);
        }
      }
      // Un disque ne compte que s'il n'a rien manqué depuis l'instantané.
      control(() -> files.keySet().forEach(d -> {
        Log log = logs.get(d);
        if (log != null && d.online() && log.since <= base[2]) log.voting = true;
      }));
    } catch (UncheckedIOException e) {
      throw e.getCause();
    } finally {
      for (FileChannel f : files.values()) f.close();
    }
  }

  private static void pour(Map<Disk, FileChannel> files, byte[] bytes, long at) {
    Map<Disk, Future<?>> work = new HashMap<>();
    files.forEach((d, f) -> work.put(d, d.submit(() -> { Disk.writeFully(f, ByteBuffer.wrap(bytes), at); return null; })));
    work.forEach((d, w) -> {
      try { Disk.await(w); } catch (IOException e) { d.failed(e); FileChannel f = files.remove(d); try { f.close(); } catch (IOException x) { /* Disque écarté. */ } }
    });
  }

  private static long number(Path file) {
    String name = file.getFileName().toString();
    return name.matches("(journal|instantane)-\\d+") ? Long.parseLong(name.substring(name.indexOf('-') + 1)) : Long.MAX_VALUE;
  }

  // ---------------------------------------------------------------- relecture

  private static final class Scan {
    long epoch;
    long position;
    long generation;
    long snapshotSize;
    long grown;
    Path last;
    long lastEnd;
    final List<Path> beyond = new ArrayList<>();

    /** Retire la fin illisible, pour pouvoir écrire à la suite. */
    void trim() throws IOException {
      for (Path p : beyond) Files.delete(p);
      if (last == null) return;
      try (FileChannel f = FileChannel.open(last, StandardOpenOption.WRITE)) { f.truncate(lastEnd); f.force(true); }
    }
  }

  private record Line(long epoch, long position, byte[] content) {}

  /** Suit un disque aussi loin qu'il est lisible et cohérent. into : catalogue à remplir, ou null pour seulement mesurer. */
  private static Scan scan(Path meta, Catalog into) throws IOException {
    TreeMap<Long, Path> journals = new TreeMap<>(), states = new TreeMap<>();
    try (Stream<Path> files = Files.list(meta)) {
      for (Path p : files.toList()) if (number(p) != Long.MAX_VALUE) (p.getFileName().toString().startsWith("j") ? journals : states).put(number(p), p);
    }
    Scan scan = new Scan();
    scan.generation = Math.max(journals.isEmpty() ? 0 : journals.lastKey(), states.isEmpty() ? 0 : states.lastKey());
    long from = 0;
    for (var s : states.descendingMap().entrySet()) {
      Line end = snapshotEnd(s.getValue());
      if (end == null) continue;
      if (into != null) lines(s.getValue(), (l, at) -> { if (l.content[0] == '[') into.apply(READER.readValue(l.content)); return true; });
      scan.epoch = end.epoch;
      scan.position = end.position;
      scan.snapshotSize = Files.size(s.getValue());
      from = s.getKey();
      break;
    }
    boolean broken = false;
    for (Path p : journals.tailMap(from).values()) {
      if (broken) { scan.beyond.add(p); continue; }
      boolean[] first = {true};
      long[] end = {0};
      boolean complete = lines(p, (l, at) -> {
        // L'entête dit où le fichier précédent s'arrêtait : une suite qui n'en est pas une est refusée.
        if (first[0]) { if (l.epoch != scan.epoch || l.position != scan.position) return false; first[0] = false; }
        else {
          if (l.position != scan.position + 1 || l.epoch < scan.epoch) return false;
          if (into != null) into.apply(READER.readValue(l.content));
          scan.epoch = l.epoch;
          scan.position = l.position;
        }
        end[0] = at;
        return true;
      });
      if (first[0]) { scan.beyond.add(p); broken = true; continue; }
      scan.last = p;
      scan.lastEnd = end[0];
      scan.grown += end[0];
      broken = !complete;
    }
    return scan;
  }

  private static Line snapshotEnd(Path file) throws IOException {
    Line[] last = new Line[1];
    boolean complete = lines(file, (l, at) -> { last[0] = l; return true; });
    return complete && last[0] != null && new String(last[0].content, StandardCharsets.UTF_8).equals("\"fin\"") ? last[0] : null;
  }

  private interface Visitor { boolean on(Line line, long end) throws IOException; }

  /** Vrai si tout le fichier est lisible et accepté. */
  private static boolean lines(Path file, Visitor visitor) throws IOException {
    try (InputStream in = new BufferedInputStream(Files.newInputStream(file), 1 << 16)) {
      ByteArrayOutputStream line = new ByteArrayOutputStream();
      long at = 0;
      for (int c; (c = in.read()) >= 0; ) {
        at++;
        if (c != '\n') { line.write(c); continue; }
        Line parsed = parse(line.toByteArray());
        line.reset();
        if (parsed == null || !visitor.on(parsed, at)) return false;
      }
      return line.size() == 0;
    }
  }

  private static Line parse(byte[] bytes) {
    try {
      CRC32C crc = new CRC32C();
      crc.update(bytes, 9, bytes.length - 9);
      if (Long.parseLong(new String(bytes, 0, 8, StandardCharsets.US_ASCII), 16) != crc.getValue()) return null;
      int a = 9, b, c;
      for (b = a; bytes[b] != ' '; b++) { }
      for (c = b + 1; bytes[c] != ' '; c++) { }
      return new Line(Long.parseLong(new String(bytes, a, b - a, StandardCharsets.US_ASCII)), Long.parseLong(new String(bytes, b + 1, c - b - 1, StandardCharsets.US_ASCII)), java.util.Arrays.copyOfRange(bytes, c + 1, bytes.length));
    } catch (RuntimeException e) {
      return null;
    }
  }

  @Override
  public void close() {
    closed = true;
    // Réveille le fil sans interrompre une écriture en cours.
    queue.add(new Request(Set.of(), c -> new Plan<>(List.of(), null), new CompletableFuture<>(), new java.util.concurrent.atomic.AtomicBoolean()));
    try { thread.join(20_000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    snapshots.shutdownNow();
    List.copyOf(logs.keySet()).forEach(this::leave);
  }
}
