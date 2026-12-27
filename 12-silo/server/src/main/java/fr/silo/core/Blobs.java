package fr.silo.core;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.zip.CRC32C;

/**
 * Le contenu des objets, réparti sur les disques.
 *
 * <p>Le contenu est coupé en bandes de 1 Mio. Chaque bande donne un morceau par disque, précédé de sa somme de
 * contrôle : un octet abîmé se voit à la lecture, et le morceau est alors recalculé à partir des autres.
 */
public final class Blobs {
  static final int STRIPE = 1 << 20;
  private static final int HEAD = 4;

  public record Blob(String id, long size) {}

  /** Reçoit le contenu au passage, pour les empreintes. */
  public interface Tap { void accept(byte[] bytes, int length); }

  final Layout layout;
  private final int data;
  private final long reserve;
  /** Contenus en cours d'écriture, pas encore inscrits au catalogue : le ménage doit les épargner. */
  final Set<String> inFlight = ConcurrentHashMap.newKeySet();
  /** Écrits alors qu'un disque manquait. */
  private final Set<String> partial = ConcurrentHashMap.newKeySet();
  private final Map<String, Integer> readers = new HashMap<>();
  private final Set<String> doomed = new java.util.HashSet<>();
  volatile Consumer<Blob> onDamage = b -> {};

  public Blobs(Layout layout, long reserve) {
    this.layout = layout;
    this.reserve = reserve;
    data = layout.code.data;
  }

  private int chunk(long size, long stripe) {
    long length = Math.min(STRIPE, size - stripe * STRIPE);
    return (int) ((length + data - 1) / data);
  }

  long fileSize(long size) {
    long full = size / STRIPE;
    long bytes = full * (HEAD + (STRIPE + data - 1) / data);
    return size % STRIPE == 0 ? bytes : bytes + HEAD + chunk(size, full);
  }

  private long position(long stripe) { return stripe * (HEAD + (STRIPE + data - 1) / data); }

  // ---------------------------------------------------------------- écriture

  /** Écrit le flux jusqu'au bout. Au retour, le contenu est à l'abri ; il reste à l'inscrire, puis à appeler {@link #settled}. */
  public Blob write(InputStream in, Tap tap) throws IOException {
    for (Disk d : layout.disks) {
      if (d.online() && d.root.toFile().getUsableSpace() < reserve) throw new Unavailable("Il n'y a plus de place");
    }
    String id = UUID.randomUUID().toString().replace("-", "");
    inFlight.add(id);
    int total = layout.total();
    FileChannel[] files = new FileChannel[total];
    boolean done = false;
    try {
      each(files, true, id, shard -> {
        Disk disk = layout.disk(id, shard);
        files[shard] = FileChannel.open(disk.blob(id), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
      });
      byte[] stripe = new byte[STRIPE];
      byte[][] shards = new byte[total][(STRIPE + data - 1) / data];
      long size = 0;
      for (long n = 0; ; n++) {
        int length = in.readNBytes(stripe, 0, STRIPE);
        if (length == 0) break;
        int chunk = (length + data - 1) / data;
        java.util.Arrays.fill(stripe, length, STRIPE, (byte) 0);
        for (int i = 0; i < data; i++) {
          int from = Math.min(i * chunk, STRIPE), part = Math.min(chunk, STRIPE - from);
          System.arraycopy(stripe, from, shards[i], 0, part);
          java.util.Arrays.fill(shards[i], part, chunk, (byte) 0);
        }
        layout.code.encode(shards, chunk);
        long at = position(n);
        List<Future<?>> work = start(files, false, id, shard -> {
          Disk.writeFully(files[shard], ByteBuffer.allocate(HEAD).putInt(0, sum(shards[shard], chunk)), at);
          Disk.writeFully(files[shard], ByteBuffer.wrap(shards[shard], 0, chunk), at + HEAD);
        });
        // Les empreintes se calculent pendant que les disques écrivent.
        try { tap.accept(stripe, length); } finally { finish(files, id, work); }
        size += length;
        if (length < STRIPE) break;
      }
      each(files, false, id, shard -> {
        files[shard].force(true);
        Disk.syncDirectory(layout.disk(id, shard).blob(id).getParent());
      });
      for (FileChannel f : files) if (f == null) partial.add(id);
      done = true;
      return new Blob(id, size);
    } finally {
      for (FileChannel f : files) if (f != null) try { f.close(); } catch (IOException e) { /* Déjà forcé sur le disque. */ }
      if (!done) { erase(id); inFlight.remove(id); }
    }
  }

  /** Le contenu est inscrit au catalogue, ou abandonné. */
  public void settled(Blob blob, boolean kept) {
    if (!kept) erase(blob.id);
    inFlight.remove(blob.id);
    if (partial.remove(blob.id) && kept) onDamage.accept(blob);
  }

  private interface Work { void on(int shard) throws IOException; }

  private void each(FileChannel[] files, boolean opening, String id, Work work) {
    finish(files, id, start(files, opening, id, work));
  }

  private List<Future<?>> start(FileChannel[] files, boolean opening, String id, Work work) {
    List<Future<?>> started = new ArrayList<>(files.length);
    for (int i = 0; i < files.length; i++) {
      int shard = i;
      Disk disk = layout.disk(id, i);
      started.add(disk.online() && (opening || files[i] != null) ? disk.submit(() -> { work.on(shard); return null; }) : null);
    }
    return started;
  }

  /** Attend tous les disques, écarte ceux qui échouent, et renonce s'il n'en reste pas assez. */
  private void finish(FileChannel[] files, String id, List<Future<?>> work) {
    int good = 0;
    for (int i = 0; i < files.length; i++) {
      if (work.get(i) != null) {
        try {
          Disk.await(work.get(i));
          good++;
          continue;
        } catch (IOException e) {
          layout.disk(id, i).failed(e);
        }
      }
      if (files[i] != null) try { files[i].close(); } catch (IOException e) { /* Le disque est déjà écarté. */ }
      files[i] = null;
    }
    if (good < layout.majority) throw new Unavailable("Trop de disques manquent pour écrire");
  }

  private static int sum(byte[] bytes, int length) {
    CRC32C crc = new CRC32C();
    crc.update(bytes, 0, length);
    return (int) crc.getValue();
  }

  // ---------------------------------------------------------------- lecture

  /** Empêche l'effacement pendant une lecture. */
  synchronized void hold(String id) { readers.merge(id, 1, Integer::sum); }

  synchronized void release(String id) {
    if (readers.merge(id, -1, (a, b) -> a + b == 0 ? null : a + b) == null && doomed.remove(id)) erase(id);
  }

  /** Efface un contenu dont plus personne ne parle, après la dernière lecture en cours. */
  synchronized void discard(String id) {
    if (readers.containsKey(id)) doomed.add(id);
    else erase(id);
  }

  private void erase(String id) {
    for (Disk d : layout.disks) if (d.online()) d.submit(() -> Files.deleteIfExists(d.blob(id)));
  }

  /** Écrit une portion du contenu dans out, en réparant à la volée ce qui manque. */
  public void read(Blob blob, long from, long length, OutputStream out) throws IOException {
    if (length <= 0) return;
    try (Reader reader = new Reader(blob, d -> true)) {
      long end = from + length;
      for (long n = from / STRIPE; n * STRIPE < end; n++) {
        int chunk = chunk(blob.size, n);
        int start = (int) Math.max(0, from - n * STRIPE), stop = (int) Math.min(Math.min(STRIPE, blob.size - n * STRIPE), end - n * STRIPE);
        byte[][] shards = reader.stripe(n, start / chunk, (stop - 1) / chunk);
        for (int i = start / chunk; i * chunk < stop; i++) {
          int a = Math.max(0, start - i * chunk), b = Math.min(chunk, stop - i * chunk);
          out.write(shards[i], a, b - a);
        }
      }
      if (reader.damaged) onDamage.accept(blob);
    }
  }

  /** Lecteur d'un contenu. Un morceau illisible n'est plus demandé ensuite, sauf si seule sa somme était fausse. */
  private final class Reader implements AutoCloseable {
    private final Blob blob;
    private final Predicate<Disk> allowed;
    private final FileChannel[] files = new FileChannel[layout.total()];
    private final boolean[] gone = new boolean[layout.total()];
    private final byte[][] shards = new byte[layout.total()][];
    boolean damaged;

    Reader(Blob blob, Predicate<Disk> allowed) {
      this.blob = blob;
      this.allowed = allowed;
    }

    /** Morceaux de la bande n, justes au moins de first à last. */
    byte[][] stripe(long n, int first, int last) throws IOException {
      int chunk = chunk(blob.size, n);
      boolean[] present = new boolean[layout.total()];
      load(n, chunk, present, first, last);
      boolean whole = true;
      for (int i = first; i <= last; i++) whole &= present[i];
      if (whole) return shards;
      // Il manque un morceau : tous les autres sont lus, et les données refaites.
      load(n, chunk, present, 0, layout.total() - 1);
      int good = 0;
      for (boolean p : present) if (p) good++;
      if (good < data) throw new Unavailable("Trop de morceaux manquent pour lire cet objet");
      for (int i = 0; i < shards.length; i++) if (shards[i] == null) shards[i] = new byte[(STRIPE + data - 1) / data];
      layout.code.repair(shards, present, chunk);
      return shards;
    }

    private void load(long n, int chunk, boolean[] present, int first, int last) {
      List<Future<Boolean>> work = new ArrayList<>();
      for (int i = first; i <= last; i++) {
        int shard = i;
        Disk disk = layout.disk(blob.id, i);
        work.add(present[i] || gone[i] || !disk.online() || !allowed.test(disk) ? null : disk.submit(() -> {
          if (files[shard] == null) files[shard] = FileChannel.open(disk.blob(blob.id), StandardOpenOption.READ);
          if (shards[shard] == null) shards[shard] = new byte[(STRIPE + data - 1) / data];
          long at = position(n);
          ByteBuffer head = ByteBuffer.allocate(HEAD);
          return fill(files[shard], head, at) && fill(files[shard], ByteBuffer.wrap(shards[shard], 0, chunk), at + HEAD) && head.getInt(0) == sum(shards[shard], chunk);
        }));
      }
      for (int i = first; i <= last; i++) {
        Future<Boolean> w = work.get(i - first);
        if (w == null) continue;
        Disk disk = layout.disk(blob.id, i);
        try {
          present[i] = Disk.await(w);
          if (!present[i]) { damaged = true; disk.corrupted.incrementAndGet(); }
        } catch (NoSuchFileException e) {
          gone[i] = true;
          damaged = true;
          if (!disk.stillThere()) disk.failed(e);
        } catch (IOException e) {
          gone[i] = true;
          disk.failed(e);
        }
        // Un tableau encore attendu par un disque bloqué ne doit pas resservir.
        if (gone[i]) shards[i] = null;
      }
    }

    @Override
    public void close() {
      for (FileChannel f : files) if (f != null) try { f.close(); } catch (IOException e) { /* Lecture seule. */ }
    }
  }

  private static boolean fill(FileChannel file, ByteBuffer buffer, long at) throws IOException {
    while (buffer.hasRemaining()) {
      int read = file.read(buffer, at);
      if (read < 0) return false;
      at += read;
    }
    return true;
  }

  // ---------------------------------------------------------------- réparation

  enum Health { SOUND, REPAIRED, LOST }

  /** Remet en état les morceaux absents ou, si deep, abîmés. LOST : il n'en reste pas assez. */
  Health mend(Blob blob, boolean deep) throws IOException {
    List<Disk> broken = new ArrayList<>();
    for (Disk disk : layout.disks) {
      if (!disk.online()) continue;
      try {
        if (!Disk.await(disk.submit(() -> sound(disk, blob, deep)))) broken.add(disk);
      } catch (IOException e) {
        disk.failed(e);
      }
    }
    if (broken.isEmpty()) return Health.SOUND;
    int total = layout.total();
    Map<Disk, FileChannel> files = new ConcurrentHashMap<>();
    try (Reader reader = new Reader(blob, d -> !broken.contains(d))) {
      on(broken, blob, d -> files.put(d, FileChannel.open(part(d, blob), StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)));
      for (long n = 0; n * STRIPE < blob.size; n++) {
        // Demander tous les morceaux oblige à recalculer ceux des disques écartés.
        byte[][] shards = reader.stripe(n, 0, total - 1);
        int chunk = chunk(blob.size, n);
        long at = position(n);
        on(broken, blob, d -> {
          byte[] shard = shards[layout.shard(blob.id, d)];
          Disk.writeFully(files.get(d), ByteBuffer.allocate(HEAD).putInt(0, sum(shard, chunk)), at);
          Disk.writeFully(files.get(d), ByteBuffer.wrap(shard, 0, chunk), at + HEAD);
        });
      }
      on(broken, blob, d -> {
        files.get(d).force(true);
        Files.move(part(d, blob), d.blob(blob.id), StandardCopyOption.ATOMIC_MOVE);
        Disk.syncDirectory(d.blob(blob.id).getParent());
        d.repaired.incrementAndGet();
      });
      return Health.REPAIRED;
    } catch (Unavailable e) {
      return Health.LOST;
    } finally {
      for (var f : files.entrySet()) {
        f.getValue().close();
        try { Files.deleteIfExists(part(f.getKey(), blob)); } catch (IOException e) { /* Le prochain ménage s'en chargera. */ }
      }
    }
  }

  private interface Write { void on(Disk disk) throws IOException; }

  /** Un disque qui refuse l'écriture est écarté ; la réparation continue pour les autres. */
  private static void on(List<Disk> disks, Blob blob, Write work) {
    for (Disk d : disks) {
      if (!d.online()) continue;
      try { Disk.await(d.submit(() -> { work.on(d); return null; })); } catch (IOException e) { d.failed(e); }
    }
  }

  private static Path part(Disk disk, Blob blob) { return disk.blob(blob.id).resolveSibling(blob.id + ".tmp"); }

  private boolean sound(Disk disk, Blob blob, boolean deep) throws IOException {
    try (FileChannel file = FileChannel.open(disk.blob(blob.id), StandardOpenOption.READ)) {
      if (file.size() != fileSize(blob.size)) return false;
      if (!deep) return true;
      byte[] bytes = new byte[(STRIPE + data - 1) / data];
      for (long n = 0; n * STRIPE < blob.size; n++) {
        ByteBuffer head = ByteBuffer.allocate(HEAD);
        int chunk = chunk(blob.size, n);
        if (!fill(file, head, position(n)) || !fill(file, ByteBuffer.wrap(bytes, 0, chunk), position(n) + HEAD) || head.getInt(0) != sum(bytes, chunk)) {
          disk.corrupted.incrementAndGet();
          return false;
        }
      }
      return true;
    } catch (NoSuchFileException e) {
      if (!disk.stillThere()) throw e;
      return false;
    }
  }
}
