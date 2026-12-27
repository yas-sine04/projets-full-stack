package fr.loupe.index;

import java.io.BufferedOutputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.zip.CRC32C;

/** Écrit un fichier, le termine par sa somme de contrôle et attend qu'il soit réellement sur le disque. */
final class Output implements AutoCloseable {
  private final FileOutputStream file;
  private final BufferedOutputStream out;
  private final CRC32C sum = new CRC32C();
  private final byte[] pending = new byte[8192];
  private int filled;
  private long written;

  Output(Path path) throws IOException {
    file = new FileOutputStream(path.toFile());
    out = new BufferedOutputStream(file, 1 << 16);
  }

  long position() {
    return written + filled;
  }

  void raw(int b) throws IOException {
    if (filled == pending.length) flush();
    pending[filled++] = (byte) b;
  }

  void number(int value) throws IOException {
    while ((value & ~0x7f) != 0) {
      raw(value & 0x7f | 0x80);
      value >>>= 7;
    }
    raw(value);
  }

  void wide(long value) throws IOException {
    for (int shift = 56; shift >= 0; shift -= 8) raw((int) (value >>> shift));
  }

  void text(String text) throws IOException {
    var bytes = text.getBytes(StandardCharsets.UTF_8);
    number(bytes.length);
    for (byte b : bytes) raw(b);
  }

  private void flush() throws IOException {
    sum.update(pending, 0, filled);
    out.write(pending, 0, filled);
    written += filled;
    filled = 0;
  }

  void finish() throws IOException {
    flush();
    wide(sum.getValue());
    out.write(pending, 0, filled);
    out.flush();
    file.getFD().sync();
  }

  @Override
  public void close() throws IOException {
    file.close();
  }
}
