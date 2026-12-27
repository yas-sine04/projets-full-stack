package fr.loupe.index;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.zip.CRC32C;

/**
 * Index sur disque : une liste de segments immuables et, pour chacun, les documents supprimés depuis.
 *
 * <p>Cette liste est dans un seul fichier, remplacé d'un coup : après un arrêt à n'importe quel moment, on retrouve soit
 * l'état d'avant, soit celui d'après. Une recherche travaille sur l'état publié quand elle commence et n'attend jamais
 * une écriture.
 */
public final class Index {
  /** Au-delà de ce nombre de segments de taille comparable, ils sont réunis. */
  private static final int MERGE = 8;
  private static final long MAX_SEGMENT = 1L << 30;
  private static final long MAGIC = 0x4c4f5550_10000001L;

  record Part(Segment segment, BitSet deleted) {}

  record Snapshot(UUID id, long generation, List<Part> parts) {}

  private final Path folder;
  private volatile Snapshot current;
  private int nextNumber;

  private Index(Path folder, Snapshot start) {
    this.folder = folder;
    this.current = start;
    nextNumber = start.parts.stream().mapToInt(p -> p.segment.number).max().orElse(0) + 1;
  }

  /** Ouvre l'index du dossier, ou en crée un vide, reconnaissable à son nouvel identifiant. */
  public static Index open(Path folder) throws IOException {
    Files.createDirectories(folder);
    if (!Files.exists(folder.resolve("manifeste"))) return create(folder);
    var index = new Index(folder, readManifest(folder));
    index.clean();
    return index;
  }

  public static Index create(Path folder) throws IOException {
    Files.createDirectories(folder);
    var index = new Index(folder, new Snapshot(UUID.randomUUID(), 0, List.of()));
    index.publish(List.of());
    index.clean();
    return index;
  }

  public UUID id() {
    return current.id;
  }

  /** Augmente à chaque écriture. */
  public long generation() {
    return current.generation;
  }

  public int size() {
    return current.parts.stream().mapToInt(p -> p.segment.count - p.deleted.cardinality()).sum();
  }

  int segments() {
    return current.parts.size();
  }

  Snapshot snapshot() {
    return current;
  }

  /** Ajoute ou remplace des documents et en retire d'autres, d'un seul coup. Refaire le même appel ne change rien au contenu. */
  public synchronized void apply(Collection<Document> documents, Collection<Long> removed) throws IOException {
    // Le dernier l'emporte si un document est donné deux fois.
    var added = new LinkedHashMap<Long, Document>();
    for (var d : documents) added.put(d.id(), d);
    var gone = new HashSet<>(removed);
    gone.addAll(added.keySet());
    var parts = new ArrayList<Part>();
    for (var part : current.parts) {
      BitSet deleted = null;
      for (long id : gone) {
        int rank = part.segment.rank(id);
        if (rank < 0 || part.deleted.get(rank)) continue;
        // Copie : l'ancien ensemble sert encore aux recherches en cours.
        if (deleted == null) deleted = (BitSet) part.deleted.clone();
        deleted.set(rank);
      }
      var kept = deleted == null ? part : new Part(part.segment, deleted);
      if (kept.deleted.cardinality() < kept.segment.count) parts.add(kept);
    }
    removed.stream().filter(added::containsKey).findFirst().ifPresent(id -> {
      throw new IllegalArgumentException("Document " + id + " à la fois ajouté et retiré");
    });
    if (!added.isEmpty()) {
      int number = nextNumber++;
      Segment.write(folder, number, List.copyOf(added.values()));
      parts.add(new Part(Segment.open(folder, number), new BitSet()));
    }
    publish(parts);
    merge();
    clean();
  }

  /** Réunit les petits segments tant qu'il y en a trop. Chaque document n'est ainsi réécrit que quelques fois dans sa vie. */
  private void merge() throws IOException {
    while (true) {
      var chosen = choose(current.parts);
      if (chosen.isEmpty()) return;
      int number = nextNumber++;
      Segment.merge(folder, number, chosen.stream().map(Part::segment).toList(), chosen.stream().map(Part::deleted).toList());
      var parts = new ArrayList<>(current.parts);
      parts.removeAll(chosen);
      parts.add(new Part(Segment.open(folder, number), new BitSet()));
      publish(parts);
    }
  }

  private static List<Part> choose(List<Part> parts) {
    // Un segment à moitié vide est réécrit seul.
    for (var p : parts) if (p.deleted.cardinality() * 2 > p.segment.count && p.segment.count > 100) return List.of(p);
    for (long limit = 1 << 20; ; limit *= MERGE) {
      long level = limit;
      var small = parts.stream().filter(p -> p.segment.size <= level).toList();
      if (small.size() >= MERGE && small.stream().mapToLong(p -> p.segment.size).sum() <= MAX_SEGMENT) return small;
      if (limit >= MAX_SEGMENT) return List.of();
    }
  }

  // Manifeste

  private void publish(List<Part> parts) throws IOException {
    var next = new Snapshot(current.id, current.generation + 1, List.copyOf(parts));
    var temporary = folder.resolve("manifeste.nouveau");
    try (var out = new Output(temporary)) {
      out.wide(MAGIC);
      out.wide(next.id.getMostSignificantBits());
      out.wide(next.id.getLeastSignificantBits());
      out.wide(next.generation);
      out.number(parts.size());
      for (var p : parts) {
        out.number(p.segment.number);
        var words = p.deleted.toLongArray();
        out.number(words.length);
        for (long w : words) out.wide(w);
      }
      out.finish();
    }
    Files.move(temporary, folder.resolve("manifeste"), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    // Le changement de nom n'est durable qu'une fois le dossier lui-même écrit.
    try (var directory = FileChannel.open(folder, StandardOpenOption.READ)) {
      directory.force(true);
    }
    current = next;
  }

  private static Snapshot readManifest(Path folder) throws IOException {
    try {
      var bytes = Files.readAllBytes(folder.resolve("manifeste"));
      var buffer = ByteBuffer.wrap(bytes);
      var sum = new CRC32C();
      sum.update(bytes, 0, bytes.length - 8);
      if (sum.getValue() != buffer.getLong(bytes.length - 8) || buffer.getLong(0) != MAGIC) throw new IOException("somme de contrôle fausse");
      var in = new Bytes(buffer, 8);
      var id = new UUID(in.wide(), in.wide());
      long generation = in.wide();
      var parts = new ArrayList<Part>();
      for (int n = in.number(); n > 0; n--) {
        int number = in.number();
        var words = new long[in.number()];
        for (int i = 0; i < words.length; i++) words[i] = in.wide();
        parts.add(new Part(Segment.open(folder, number), BitSet.valueOf(words)));
      }
      return new Snapshot(id, generation, List.copyOf(parts));
    } catch (CorruptIndexException e) {
      throw e;
    } catch (IOException | RuntimeException e) {
      throw new CorruptIndexException("Manifeste illisible", e);
    }
  }

  /** Efface les segments que le manifeste ne cite plus. Une recherche en cours garde l'accès aux siens. */
  private void clean() throws IOException {
    var kept = new HashSet<>(Set.of("manifeste"));
    for (var p : current.parts) kept.add(Segment.file(folder, p.segment.number).getFileName().toString());
    try (var files = Files.newDirectoryStream(folder, f -> f.getFileName().toString().matches("segment-\\d+|manifeste\\.nouveau") && !kept.contains(f.getFileName().toString()))) {
      for (var file : files) Files.delete(file);
    }
  }
}
