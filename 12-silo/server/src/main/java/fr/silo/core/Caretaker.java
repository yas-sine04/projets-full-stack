package fr.silo.core;

import fr.silo.core.Blobs.Blob;
import fr.silo.core.Blobs.Health;
import fr.silo.core.Change.Rule;
import fr.silo.core.Change.Version;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Le gardien : remet en service les disques revenus, refait les morceaux manquants, relit tout de temps en temps, fait le ménage. */
public final class Caretaker implements AutoCloseable {
  private static final Logger LOG = LoggerFactory.getLogger(Caretaker.class);
  private static final long DAY = 86_400_000L;

  /** Passage en cours sur tous les contenus. deep : chaque octet est relu. */
  public record Pass(boolean deep, long started, long done, long total, long repaired) {}

  private record Task(Blob blob, boolean deep) {}

  private static final long WEEK = 7L * 24 * 3600 * 1000, TEN_MINUTES = 600_000;
  private static final String LAST_DEEP = "relecture";

  private final Store store;
  private final LinkedBlockingQueue<Task> tasks = new LinkedBlockingQueue<>();
  private final Set<String> queued = ConcurrentHashMap.newKeySet();
  private final Map<String, Blob> lost = new ConcurrentHashMap<>();
  private final List<Thread> threads = new ArrayList<>();
  private volatile Pass pass;
  private final long startedAt = System.currentTimeMillis();
  private volatile long lastDeep;
  private volatile boolean passAsked;
  private volatile boolean closed;

  Caretaker(Store store) {
    this.store = store;
    store.blobs.onDamage = b -> { if (queued.add(b.id())) tasks.add(new Task(b, true)); };
  }

  void start() {
    for (Disk d : store.layout.disks) lastDeep = Math.max(lastDeep, readLastDeep(d));
    threads.add(Thread.ofPlatform().daemon().name("gardien").start(() -> every(1000, this::watch)));
    threads.add(Thread.ofPlatform().daemon().name("réparation").start(this::repair));
    threads.add(Thread.ofPlatform().daemon().name("nettoyage").start(() -> every(TEN_MINUTES, this::tidy)));
  }

  public Pass pass() { return pass; }
  public long lastDeep() { return lastDeep; }
  public boolean busy() { return pass != null || passAsked || !tasks.isEmpty() || !queued.isEmpty(); }

  /** Contenus dont il ne reste pas assez de morceaux, et les objets qui en dépendent. */
  public List<String> lostObjects() {
    lost.keySet().removeIf(id -> !store.catalog.uses(id));
    if (lost.isEmpty()) return List.of();
    List<String> names = new ArrayList<>();
    for (var b : store.catalog.buckets.values()) b.objects.forEach((key, versions) -> { if (names.size() < 100 && versions.stream().flatMap(v -> v.blobs().stream()).anyMatch(x -> lost.containsKey(x.id()))) names.add(b.name + "/" + key); });
    return names;
  }

  private void tidy() {
    expire();
    long now = System.currentTimeMillis();
    // Pas au démarrage même, qui a mieux à faire que de tout relire.
    if (now - startedAt > TEN_MINUTES / 2) deepIfDue(now);
  }

  /** Relit tout si la dernière relecture achevée date de plus d'une semaine, redémarrages compris. */
  public void deepIfDue(long now) {
    if (now - lastDeep >= WEEK && !busy()) askPass(true);
  }

  private static long readLastDeep(Disk d) {
    try {
      return d.online() ? Disk.await(d.submit(() -> { Path f = d.root.resolve(LAST_DEEP); return Files.exists(f) ? Long.parseLong(Files.readString(f).strip()) : 0L; })) : 0;
    } catch (IOException | NumberFormatException e) {
      return 0;
    }
  }

  /** Une date perdue ou coupée ne coûte qu'une relecture de plus : inutile de forcer l'écriture. */
  private void deepDone(long now) {
    lastDeep = now;
    for (Disk d : store.layout.disks) {
      if (d.online()) d.submit(() -> Files.writeString(d.root.resolve(LAST_DEEP), Long.toString(now)));
    }
  }

  private void every(long millis, Runnable work) {
    while (!closed) {
      try {
        work.run();
      } catch (RuntimeException e) {
        if (!closed) LOG.warn("{} : {}", Thread.currentThread().getName(), e.toString());
      }
      try { Thread.sleep(millis); } catch (InterruptedException e) { return; }
    }
  }

  // ---------------------------------------------------------------- disques

  private synchronized void watch() {
    for (Disk d : store.layout.disks) {
      if (closed) return;
      if (d.online() && !d.stillThere()) d.failed(new IOException("Dossier absent"));
      if (!d.online() && d.probe()) { store.journal.detach(d); d.restored(); }
      if (d.online() && !store.journal.follows(d)) {
        try {
          store.journal.attach(d);
        } catch (IOException e) {
          d.failed(e);
        }
      }
      if (d.online() && store.journal.follows(d) && !d.complete && pass == null) askPass(false);
    }
  }

  /** Met en service un disque vide à la place d'un disque perdu. */
  public synchronized void adopt(int slot) {
    Disk d = store.layout.disks.get(slot);
    d.probe();
    if (d.state() != Disk.State.BLANK) throw new Refused(409, "InvalidRequest", "Ce disque n'est pas vide.");
    try {
      Disk.await(d.submit(() -> { Layout.prepare(d.root, d.format); Files.createDirectories(d.meta()); return null; }));
      store.layout.lock(d);
    } catch (IOException e) {
      throw new Unavailable("Le disque ne peut pas être préparé : " + e.getMessage());
    }
    watch();
  }

  // ---------------------------------------------------------------- réparation

  /** Demande un passage sur tous les contenus. */
  public void askPass(boolean deep) {
    if (deep) lastDeep = 0;
    if (deep || !passAsked) { passAsked = true; tasks.add(new Task(null, deep)); }
  }

  private void repair() {
    while (!closed) {
      try {
        Task task = tasks.poll(1, TimeUnit.MINUTES);
        if (task == null) continue;
        if (task.blob != null) { mend(task.blob, task.deep); queued.remove(task.blob.id()); }
        else passOver(task.deep);
      } catch (InterruptedException e) {
        return;
      } catch (Exception e) {
        if (!closed) LOG.warn("Réparation : {}", e.toString());
        pass = null;
      }
    }
  }

  private Health mend(Blob blob, boolean deep) throws IOException {
    store.blobs.hold(blob.id());
    try {
      if (!store.catalog.uses(blob.id())) return Health.SOUND;
      Health health = store.blobs.mend(blob, deep);
      if (health == Health.LOST) { if (lost.put(blob.id(), blob) == null) LOG.error("Contenu {} : il ne reste pas assez de morceaux", blob.id()); }
      else lost.remove(blob.id());
      return health;
    } finally {
      store.blobs.release(blob.id());
    }
  }

  private void passOver(boolean deep) throws IOException {
    passAsked = false;
    List<Disk> present = store.layout.disks.stream().filter(Disk::online).toList();
    long total = store.catalog.blobCount(), done = 0, repaired = 0, started = System.currentTimeMillis();
    pass = new Pass(deep, started, 0, total, 0);
    for (Disk d : present) sweep(d);
    for (Blob blob : store.catalog.blobs()) {
      if (closed) return;
      if (mend(blob, deep) == Health.REPAIRED) repaired++;
      pass = new Pass(deep, started, ++done, Math.max(total, done), repaired);
    }
    for (Disk d : present) if (d.online() && store.journal.trusts(d)) d.complete = true;
    if (deep) deepDone(System.currentTimeMillis());
    if (repaired > 0) LOG.info("{} contenus réparés", repaired);
    pass = null;
  }

  /** Efface les morceaux dont aucun objet ne parle : restes d'un arrêt brutal, ou effacements manqués pendant une absence. */
  private void sweep(Disk disk) throws IOException {
    for (int i = 0; i < 256; i++) {
      Path folder = disk.root.resolve("data").resolve("%02x".formatted(i));
      List<Path> files;
      try (Stream<Path> list = Files.list(folder)) {
        files = list.toList();
      } catch (IOException e) {
        disk.failed(e);
        return;
      }
      for (Path f : files) {
        String id = f.getFileName().toString().replace(".tmp", "");
        // Dans cet ordre : un contenu passe de « en cours » à « inscrit », jamais l'inverse.
        if (store.blobs.inFlight.contains(id) || store.catalog.uses(id)) continue;
        store.blobs.discard(id);
      }
    }
  }

  // ---------------------------------------------------------------- règles de nettoyage

  /** Applique les règles de durée de vie des compartiments. */
  public void expire() { expire(System.currentTimeMillis()); }

  void expire(long now) {
    if (!store.journal.writable()) return;
    for (var bucket : store.catalog.buckets.values()) {
      for (Rule rule : bucket.rules) {
        if (!rule.enabled()) continue;
        String prefix = rule.prefix() == null ? "" : rule.prefix();
        for (var e : bucket.objects.tailMap(prefix, true).entrySet()) {
          if (closed || !e.getKey().startsWith(prefix)) break;
          List<Store.Target> targets = new ArrayList<>();
          List<Version> versions = e.getValue();
          Version latest = versions.getFirst();
          if (rule.days() > 0 && !latest.marker() && latest.time() + rule.days() * DAY <= now) targets.add(new Store.Target(e.getKey(), null));
          if (rule.loneMarkers() && latest.marker() && versions.size() == 1) targets.add(new Store.Target(e.getKey(), latest.id()));
          // Une version devient ancienne le jour où une autre la remplace.
          if (rule.oldVersionDays() > 0) for (int i = 1; i < versions.size(); i++) if (versions.get(i - 1).time() + rule.oldVersionDays() * DAY <= now) targets.add(new Store.Target(e.getKey(), versions.get(i).id()));
          for (Store.Target t : targets) {
            // Remplacé depuis la lecture : ce n'est plus le même objet.
            if (t.id() == null && bucket.objects.getOrDefault(t.key(), List.of()).stream().findFirst().orElse(null) != latest) continue;
            store.delete(bucket.name, List.of(t));
          }
        }
        if (rule.uploadDays() > 0) for (var u : bucket.uploads.values()) if (u.about.key().startsWith(prefix) && u.about.time() + rule.uploadDays() * DAY <= now) store.abort(bucket.name, u.about.key(), u.about.id());
      }
    }
  }

  @Override
  public void close() {
    closed = true;
    threads.forEach(Thread::interrupt);
    for (Thread t : threads) try { t.join(20_000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
  }
}
