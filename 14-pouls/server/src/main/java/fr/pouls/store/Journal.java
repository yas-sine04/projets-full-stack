package fr.pouls.store;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.zip.CRC32C;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Ce qui est en mémoire et pas encore dans un bloc, relu au démarrage. Chaque enregistrement porte sa longueur et son
 * empreinte : après une coupure, la lecture s'arrête au premier incomplet.
 */
final class Journal implements AutoCloseable {
  private static final Logger LOG = LoggerFactory.getLogger(Journal.class);

  interface Reader { void read(ByteBuffer body); }

  private final Path folder;
  private long number;
  private volatile FileChannel file;
  private volatile boolean dirty;

  Journal(Path folder, Reader reader) throws IOException {
    this.folder = folder;
    Files.createDirectories(folder);
    for (var f : files()) { replay(f, reader); number = numberOf(f); }
    open(++number);
  }

  private List<Path> files() throws IOException {
    try (var all = Files.list(folder)) { return all.filter(f -> f.getFileName().toString().matches("\\d{10}")).sorted().toList(); }
  }
  private static long numberOf(Path f) { return Long.parseLong(f.getFileName().toString()); }
  private Path path(long n) { return folder.resolve("%010d".formatted(n)); }

  private void open(long n) throws IOException { file = FileChannel.open(path(n), StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.APPEND); }

  private void replay(Path path, Reader reader) throws IOException {
    try (var in = FileChannel.open(path)) {
      var head = ByteBuffer.allocate(8);
      long position = 0, size = in.size();
      while (position + 8 <= size) {
        head.clear();
        fill(in, head, position);
        int length = head.getInt(0);
        if (length < 0 || position + 8 + length > size) break;
        var body = ByteBuffer.allocate(length);
        fill(in, body, position + 8);
        if (crc(body.array(), length) != head.getInt(4)) break;
        reader.read(body.flip());
        position += 8 + length;
      }
      if (position < size) LOG.warn("Journal {} : {} octets illisibles à la fin, laissés de côté (normal après une coupure)", path.getFileName(), size - position);
    }
  }

  private static void fill(FileChannel in, ByteBuffer into, long position) throws IOException {
    while (into.hasRemaining()) if (in.read(into, position + into.position()) < 0) throw new IOException("Fichier plus court que prévu");
  }

  static int crc(byte[] bytes, int length) { var c = new CRC32C(); c.update(bytes, 0, length); return (int) c.getValue(); }

  void write(Buffer body) throws IOException { write(file, body); dirty = true; }

  private static void write(FileChannel file, Buffer body) throws IOException {
    long before = file.size();
    var record = ByteBuffer.allocate(8 + body.size).putInt(body.size).putInt(crc(body.bytes, body.size)).put(body.bytes, 0, body.size).flip();
    try {
      while (record.hasRemaining()) file.write(record);
    } catch (IOException e) {
      // Un morceau d'enregistrement au milieu du fichier rendrait la suite illisible.
      file.truncate(before);
      throw e;
    }
  }

  void sync() throws IOException {
    if (!dirty) return;
    dirty = false;
    try { file.force(false); } catch (java.nio.channels.ClosedChannelException e) { /* remplacé entre-temps, et synchronisé alors */ }
  }

  interface Writer { void write(Buffer body) throws IOException; }
  interface Content { void into(Writer writer) throws IOException; }

  /** Repart sur un fichier neuf qui contient tout ce qui compte encore, puis supprime les anciens. */
  void restart(Content content) throws IOException {
    var old = files();
    var draft = folder.resolve("brouillon");
    try (var out = FileChannel.open(draft, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
      content.into(body -> write(out, body));
      out.force(true);
    }
    Files.move(draft, path(number + 1), StandardCopyOption.ATOMIC_MOVE);
    Block.syncFolder(folder);
    var before = file;
    open(++number);
    before.close();
    for (var f : old) Files.delete(f);
  }

  long size() throws IOException { long n = 0; for (var f : files()) n += Files.size(f); return n; }

  @Override public void close() throws IOException { file.force(true); file.close(); }
}
