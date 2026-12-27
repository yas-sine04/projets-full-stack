package fr.pouls.store;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Octets en construction, avec des entiers de taille variable. */
final class Buffer {
  byte[] bytes = new byte[8192];
  int size;

  private void room(int n) { if (size + n > bytes.length) bytes = Arrays.copyOf(bytes, Math.max(bytes.length * 2, size + n)); }
  Buffer clear() { size = 0; return this; }
  Buffer u8(int n) { room(1); bytes[size++] = (byte) n; return this; }
  Buffer i32(int n) { room(4); ByteBuffer.wrap(bytes).putInt(size, n); size += 4; return this; }
  Buffer i64(long n) { room(8); ByteBuffer.wrap(bytes).putLong(size, n); size += 8; return this; }
  Buffer raw(byte[] b) { room(b.length); System.arraycopy(b, 0, bytes, size, b.length); size += b.length; return this; }
  Buffer var(long n) {
    room(10);
    while ((n & ~0x7fL) != 0) { bytes[size++] = (byte) (n & 0x7f | 0x80); n >>>= 7; }
    bytes[size++] = (byte) n;
    return this;
  }
  Buffer signed(long n) { return var(n << 1 ^ n >> 63); }
  Buffer text(String s) { var b = s.getBytes(StandardCharsets.UTF_8); return var(b.length).raw(b); }
  Buffer labels(Labels l) {
    var(l.size());
    for (int i = 0; i < l.size(); i++) text(l.key(i)).text(l.value(i));
    return this;
  }

  static long var(ByteBuffer in) {
    long n = 0;
    for (int shift = 0; ; shift += 7) { byte b = in.get(); n |= (b & 0x7fL) << shift; if (b >= 0) return n; }
  }
  static long signed(ByteBuffer in) { long n = var(in); return n >>> 1 ^ -(n & 1); }
  static byte[] raw(ByteBuffer in, int n) { var b = new byte[n]; in.get(b); return b; }
  static String text(ByteBuffer in) { return new String(raw(in, (int) var(in)), StandardCharsets.UTF_8); }
  static Labels labels(ByteBuffer in) {
    int n = (int) var(in);
    var pairs = new String[n * 2];
    for (int i = 0; i < n * 2; i++) pairs[i] = text(in);
    return Labels.of(pairs);
  }
}
