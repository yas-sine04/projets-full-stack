package fr.pouls.store;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.CRC32C;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Les mesures d'une période révolue, dans un fichier qui ne change plus : les morceaux compressés, puis l'index, puis
 * vingt octets qui disent où est l'index et permettent de le vérifier.
 */
final class Block {
  private static final Logger LOG = LoggerFactory.getLogger(Block.class);
  private static final long MAGIC = 0x504f554c53303031L; // « POULS001 »

  record Series(Labels labels, List<Source> chunks) {}

  final long start, end;
  final Path path;
  final long size, samples;
  final Index<Series> index = new Index<>();
  private final ByteBuffer data;

  Block(Path path) throws IOException {
    this.path = path;
    var name = path.getFileName().toString().replace(".bloc", "").split("-");
    start = Long.parseLong(name[0]);
    end = Long.parseLong(name[1]);
    try (var in = FileChannel.open(path)) {
      size = in.size();
      if (size < 28) throw new IOException("Bloc trop court");
      data = in.map(FileChannel.MapMode.READ_ONLY, 0, size);
    }
    long at = data.getLong((int) size - 20);
    if (data.getLong(0) != MAGIC || data.getLong((int) size - 8) != MAGIC || at < 8 || at > size - 20) throw new IOException("Ce n'est pas un bloc complet");
    var in = data.slice((int) at, (int) (size - 20 - at));
    if (crc(in) != data.getInt((int) size - 12)) throw new IOException("Index abîmé");
    var words = new String[(int) Buffer.var(in)];
    for (int i = 0; i < words.length; i++) words[i] = Buffer.text(in).intern();
    int count = (int) Buffer.var(in);
    long total = 0;
    for (int i = 0; i < count; i++) {
      var pairs = new String[(int) Buffer.var(in) * 2];
      for (int j = 0; j < pairs.length; j++) pairs[j] = words[(int) Buffer.var(in)];
      int parts = (int) Buffer.var(in);
      var chunks = new ArrayList<Source>(parts);
      long previous = start;
      for (int j = 0; j < parts; j++) {
        long min = previous + Buffer.var(in), max = min + Buffer.var(in);
        int offset = (int) Buffer.var(in), length = (int) Buffer.var(in), crc = in.getInt();
        previous = max;
        total += data.getShort(offset) & 0xffff;
        chunks.add(new Stored(min, max, offset, length, crc));
      }
      var s = new Series(Labels.of(pairs), chunks);
      index.add(s.labels, s);
    }
    samples = total;
  }

  private static int crc(ByteBuffer b) { var c = new CRC32C(); c.update(b.duplicate()); return (int) c.getValue(); }

  final class Stored implements Source {
    private final long min, max;
    private final int offset, length, crc;
    Stored(long min, long max, int offset, int length, int crc) { this.min = min; this.max = max; this.offset = offset; this.length = length; this.crc = crc; }
    @Override public long min() { return min; }
    @Override public long max() { return max; }

    /** null si le disque a abîmé ce morceau : on perd une demi-heure d'une série, pas le reste du bloc. */
    byte[] bytes() {
      var b = new byte[length];
      data.get(offset, b);
      if (Journal.crc(b, length) == crc) return b;
      LOG.error("Un morceau est abîmé dans {}, il est ignoré", path.getFileName());
      return null;
    }
    @Override public void read(long from, long to, Samples into) {
      var b = bytes();
      if (b != null) Chunk.read(ByteBuffer.wrap(b), from, to, into);
    }
  }

  record Part(long min, long max, byte[] bytes) {}
  interface Feed { void each(Sink sink) throws IOException; }
  interface Sink { void series(Labels labels, List<Part> parts) throws IOException; }

  /** Écrit à côté puis renomme : un bloc est entier ou n'existe pas. */
  static Block write(Path folder, long start, long end, Feed feed) throws IOException {
    var draft = folder.resolve("brouillon-" + start);
    var out = new Buffer();
    var words = new HashMap<String, Integer>();
    var list = new ArrayList<String>();
    var index = new Buffer();
    var count = new int[1];
    try (var file = FileChannel.open(draft, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
      var position = new long[1];
      out.i64(MAGIC);
      feed.each((labels, parts) -> {
        if (parts.isEmpty()) return;
        count[0]++;
        index.var(labels.size());
        for (int i = 0; i < labels.size() * 2; i++) {
          var word = i % 2 == 0 ? labels.key(i / 2) : labels.value(i / 2);
          index.var(words.computeIfAbsent(word, w -> { list.add(w); return list.size() - 1; }));
        }
        index.var(parts.size());
        long previous = start;
        for (var p : parts) {
          index.var(p.min - previous).var(p.max - p.min).var(position[0] + out.size).var(p.bytes.length).i32(Journal.crc(p.bytes, p.bytes.length));
          previous = p.max;
          out.raw(p.bytes);
          if (out.size > 1 << 20) position[0] += flush(file, out);
        }
      });
      long at = position[0] + out.size;
      var whole = new Buffer().var(list.size());
      for (var w : list) whole.text(w);
      whole.var(count[0]);
      var tail = java.util.Arrays.copyOf(index.bytes, index.size);
      whole.raw(tail);
      out.raw(java.util.Arrays.copyOf(whole.bytes, whole.size)).i64(at).i32(Journal.crc(whole.bytes, whole.size)).i64(MAGIC);
      flush(file, out);
      file.force(true);
    }
    var path = folder.resolve(start + "-" + end + ".bloc");
    Files.move(draft, path, StandardCopyOption.ATOMIC_MOVE);
    syncFolder(folder);
    return new Block(path);
  }

  private static int flush(FileChannel file, Buffer out) throws IOException {
    int n = out.size;
    var b = ByteBuffer.wrap(out.bytes, 0, n);
    while (b.hasRemaining()) file.write(b);
    out.clear();
    return n;
  }

  /** Plusieurs blocs voisins en un : les étiquettes n'y sont écrites qu'une fois. */
  static Block merge(Path folder, long start, long end, List<Block> blocks) throws IOException {
    Map<Labels, List<Source>> all = new TreeMap<>();
    for (var b : blocks) for (var s : b.index.find(List.of())) all.computeIfAbsent(s.labels, l -> new ArrayList<>()).addAll(s.chunks);
    return write(folder, start, end, sink -> {
      for (var e : all.entrySet()) {
        var parts = new ArrayList<Part>();
        for (var c : e.getValue()) { var bytes = ((Stored) c).bytes(); if (bytes != null) parts.add(new Part(c.min(), c.max(), bytes)); }
        sink.series(e.getKey(), parts);
      }
    });
  }

  static void syncFolder(Path folder) throws IOException { try (var f = FileChannel.open(folder)) { f.force(true); } }
}
