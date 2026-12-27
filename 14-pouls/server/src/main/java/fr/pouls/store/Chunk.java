package fr.pouls.store;

import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * Jusqu'à 120 mesures compressées comme dans l'article « Gorilla » (Facebook, 2015). Une mesure prise à intervalle
 * régulier ne coûte qu'un bit pour l'heure, et une valeur proche de la précédente quelques bits seulement.
 * L'écriture n'est pas synchronisée : la série s'en charge.
 */
final class Chunk {
  static final int FULL = 120;

  long min, max;
  int count;
  private byte[] bytes = new byte[64];
  private int bits;
  private long delta, last;
  private int leading = -1, trailing;

  void append(long time, double value) {
    long raw = Double.doubleToRawLongBits(value);
    if (count == 0) {
      write(time, 64);
      write(raw, 64);
      min = time;
    } else {
      long d = time - max, change = d - delta;
      if (change == 0) write(0, 1);
      else if (fits(change, 14)) { write(0b10, 2); write(change, 14); }
      else if (fits(change, 17)) { write(0b110, 3); write(change, 17); }
      else if (fits(change, 20)) { write(0b1110, 4); write(change, 20); }
      else { write(0b1111, 4); write(change, 64); }
      delta = d;
      long xor = raw ^ last;
      if (xor == 0) write(0, 1);
      else {
        int lead = Math.min(31, Long.numberOfLeadingZeros(xor)), trail = Long.numberOfTrailingZeros(xor);
        if (leading >= 0 && lead >= leading && trail >= trailing) {
          write(0b10, 2);
        } else {
          leading = lead;
          trailing = trail;
          write(0b11, 2);
          write(lead, 5);
          write(64 - lead - trail - 1, 6);
        }
        write(xor >>> trailing, 64 - leading - trailing);
      }
    }
    max = time;
    last = raw;
    count++;
  }

  private static boolean fits(long n, int bits) { return n >= -(1L << (bits - 1)) && n < 1L << (bits - 1); }

  private void write(long value, int n) {
    if (bits + n > bytes.length * 8) bytes = Arrays.copyOf(bytes, bytes.length * 2);
    while (n > 0) {
      int free = 8 - (bits & 7), take = Math.min(free, n);
      bytes[bits >> 3] |= (byte) ((value >>> (n - take) & (1 << take) - 1) << (free - take));
      bits += take;
      n -= take;
    }
  }

  /** Une copie, lisible pendant que l'écriture continue : le nombre de mesures sur deux octets, puis les bits. */
  byte[] toBytes() {
    int length = (bits + 7) / 8;
    var out = new byte[length + 2];
    out[0] = (byte) (count >> 8);
    out[1] = (byte) count;
    System.arraycopy(bytes, 0, out, 2, length);
    return out;
  }

  int size() { return bytes.length; }

  static void read(ByteBuffer data, long from, long to, Samples into) {
    var in = new Bits(data);
    int count = (int) in.read(16);
    long time = 0, delta = 0, raw = 0;
    int leading = 0, width = 0;
    for (int i = 0; i < count; i++) {
      if (i == 0) {
        time = in.read(64);
        raw = in.read(64);
      } else {
        long change = 0;
        if (in.read(1) == 1) change = in.read(1) == 0 ? in.signed(14) : in.read(1) == 0 ? in.signed(17) : in.read(1) == 0 ? in.signed(20) : in.read(64);
        delta += change;
        time += delta;
        if (in.read(1) == 1) {
          if (in.read(1) == 1) { leading = (int) in.read(5); width = (int) in.read(6) + 1; }
          raw ^= in.read(width) << (64 - leading - width);
        }
      }
      if (time > to) return;
      if (time >= from) into.add(time, Double.longBitsToDouble(raw));
    }
  }

  private static final class Bits {
    private final ByteBuffer data;
    private final int start;
    private int position;
    Bits(ByteBuffer data) { this.data = data; this.start = data.position(); }

    long read(int n) {
      long value = 0;
      while (n > 0) {
        int free = 8 - (position & 7), take = Math.min(free, n);
        value = value << take | (data.get(start + (position >> 3)) & 0xff) >> (free - take) & (1 << take) - 1;
        position += take;
        n -= take;
      }
      return value;
    }
    long signed(int n) { return read(n) << (64 - n) >> (64 - n); }
  }
}
