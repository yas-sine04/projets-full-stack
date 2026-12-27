package fr.silo.core;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

/** L'ensemble des disques et la façon d'y répartir les données. Fixé à la création, écrit sur chaque disque. */
public final class Layout implements AutoCloseable {
  static final String FILE = "silo.json";
  private static final ObjectMapper JSON = new ObjectMapper();

  /** Carte d'identité d'un disque. */
  record Format(int version, String cluster, int slot, int data, int parity) {}

  public final List<Disk> disks;
  public final ReedSolomon code;
  /** Nombre de disques qui doivent garder une écriture pour qu'elle soit confirmée. */
  public final int majority;
  private final List<FileChannel> locks = new ArrayList<>();

  private Layout(List<Disk> disks, ReedSolomon code) {
    this.disks = List.copyOf(disks);
    this.code = code;
    majority = Math.max(code.data, disks.size() / 2 + 1);
  }

  /** Retrouve les disques d'après leur identité, quel que soit l'ordre des dossiers ; les prépare s'ils sont tous neufs. */
  public static Layout open(List<Path> roots, int parity) throws IOException {
    int total = roots.size();
    if (total < 3) throw new IOException("Il faut au moins trois disques");
    if (parity < 1 || parity >= total / 2.0) throw new IOException("Le nombre de disques de secours doit être entre 1 et moins de la moitié des disques");
    if (roots.stream().map(p -> p.toAbsolutePath().normalize()).distinct().count() < total) throw new IOException("Le même dossier est donné deux fois");
    List<Format> found = new ArrayList<>();
    boolean started = false;
    for (Path root : roots) {
      Format format = Files.isDirectory(root) ? read(root) : null;
      found.add(format);
      started |= Files.exists(root.resolve("meta"));
    }
    // Sans aucun journal, rien n'a jamais été gardé : la préparation, peut-être interrompue, peut être refaite.
    if (!started) {
      String cluster = UUID.randomUUID().toString();
      for (int i = 0; i < total; i++) {
        Path root = roots.get(i);
        Files.createDirectories(root);
        if (found.get(i) == null && !empty(root)) throw new IOException("Le dossier " + root + " contient déjà autre chose");
        found.set(i, new Format(1, cluster, i, total - parity, parity));
      }
      for (int i = 0; i < total; i++) prepare(roots.get(i), found.get(i));
      for (Path root : roots) { Files.createDirectory(root.resolve("meta")); Disk.syncDirectory(root); }
    }
    Format model = found.stream().filter(f -> f != null).findFirst().orElseThrow(() -> new IOException("Aucun disque reconnu"));
    if (model.data + model.parity != total) throw new IOException("Cet ensemble a été créé avec " + (model.data + model.parity) + " disques, et non " + total);
    if (model.parity != parity) throw new IOException("Cet ensemble a été créé avec " + model.parity + " disques de secours, et non " + parity);
    Disk[] disks = new Disk[total];
    ArrayDeque<Path> others = new ArrayDeque<>();
    for (int i = 0; i < total; i++) {
      Format f = found.get(i);
      if (f == null) { others.add(roots.get(i)); continue; }
      if (!f.cluster.equals(model.cluster)) throw new IOException("Le disque " + roots.get(i) + " vient d'un autre ensemble");
      if (disks[f.slot] != null) throw new IOException("Les disques " + disks[f.slot].root + " et " + roots.get(i) + " sont des copies l'un de l'autre");
      disks[f.slot] = new Disk(f.slot, roots.get(i), f, Disk.State.ONLINE, null);
    }
    for (int i = 0; i < total; i++) {
      if (disks[i] != null) continue;
      disks[i] = new Disk(i, others.remove(), new Format(1, model.cluster, i, model.data, model.parity), Disk.State.FAILED, "Dossier absent");
      disks[i].probe();
    }
    Layout layout = new Layout(List.of(disks), new ReedSolomon(model.data, model.parity));
    for (Disk d : disks) if (d.online()) layout.lock(d);
    return layout;
  }

  /** Deux serveurs sur les mêmes disques se détruiraient l'un l'autre. */
  void lock(Disk disk) throws IOException {
    FileChannel channel = FileChannel.open(disk.root.resolve("verrou"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
    FileLock lock;
    try {
      lock = channel.tryLock();
    } catch (java.nio.channels.OverlappingFileLockException e) {
      lock = null;
    }
    if (lock == null) { channel.close(); throw new IOException("Un autre serveur utilise déjà " + disk.root); }
    synchronized (locks) { locks.add(channel); }
  }

  static void prepare(Path root, Format format) throws IOException {
    try { Files.setPosixFilePermissions(root, PosixFilePermissions.fromString("rwx------")); } catch (UnsupportedOperationException | IOException e) { /* Dossier d'un autre propriétaire : ses droits sont les siens. */ }
    for (int i = 0; i < 256; i++) Files.createDirectories(root.resolve("data").resolve("%02x".formatted(i)));
    Disk.syncDirectory(root.resolve("data"));
    Disk.writeDurably(root.resolve(FILE), JSON.writeValueAsBytes(format));
  }

  static Format read(Path root) throws IOException {
    try {
      return JSON.readValue(Files.readAllBytes(root.resolve(FILE)), Format.class);
    } catch (NoSuchFileException | NotDirectoryException e) {
      return null;
    }
  }

  static boolean empty(Path root) throws IOException {
    try (Stream<Path> files = Files.list(root)) {
      return files.allMatch(f -> f.getFileName().toString().equals("lost+found"));
    }
  }

  int total() { return disks.size(); }

  /** Emplacement du morceau n° shard. Tourne d'un objet à l'autre, pour que tous les disques travaillent autant. */
  Disk disk(String blob, int shard) { return disks.get((shard + turn(blob)) % total()); }
  int shard(String blob, Disk disk) { return Math.floorMod(disk.slot - turn(blob), total()); }
  private static int turn(String blob) { return Integer.parseInt(blob.substring(blob.length() - 4), 16); }

  @Override
  public void close() throws IOException {
    disks.forEach(Disk::close);
    synchronized (locks) { for (FileChannel c : locks) c.close(); }
  }
}
