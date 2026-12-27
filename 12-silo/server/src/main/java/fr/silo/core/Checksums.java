package fr.silo.core;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.CRC32C;
import java.util.zip.Checksum;

/** Les cinq empreintes que S3 sait vérifier. */
public final class Checksums {
  public static final List<String> ALL = List.of("CRC32", "CRC32C", "CRC64NVME", "SHA1", "SHA256");

  private Checksums() {}

  public interface Sum {
    void update(byte[] bytes, int length);
    byte[] value();
    default String base64() { return Base64.getEncoder().encodeToString(value()); }
  }

  public static Sum of(String algorithm) {
    return switch (algorithm) {
      case "CRC32" -> crc(new CRC32());
      case "CRC32C" -> crc(new CRC32C());
      case "CRC64NVME" -> new Crc64();
      case "SHA1" -> digest(sha("SHA-1"));
      case "SHA256" -> digest(sha("SHA-256"));
      default -> throw Refused.request("Empreinte inconnue : " + algorithm);
    };
  }

  public static MessageDigest sha(String name) {
    try {
      return MessageDigest.getInstance(name);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static Sum crc(Checksum crc) {
    return new Sum() {
      public void update(byte[] bytes, int length) { crc.update(bytes, 0, length); }
      public byte[] value() { return ByteBuffer.allocate(4).putInt((int) crc.getValue()).array(); }
    };
  }

  private static Sum digest(MessageDigest digest) {
    return new Sum() {
      public void update(byte[] bytes, int length) { digest.update(bytes, 0, length); }
      public byte[] value() { return digest.digest(); }
    };
  }

  private static final long POLYNOMIAL = 0x9A6C9329AC4BC9B5L;
  /** Huit tables : huit octets par tour au lieu d'un. */
  private static final long[][] TABLES = new long[8][256];

  static {
    for (int i = 0; i < 256; i++) {
      long c = i;
      for (int k = 0; k < 8; k++) c = (c & 1) != 0 ? (c >>> 1) ^ POLYNOMIAL : c >>> 1;
      TABLES[0][i] = c;
    }
    for (int t = 1; t < 8; t++) for (int i = 0; i < 256; i++) TABLES[t][i] = (TABLES[t - 1][i] >>> 8) ^ TABLES[0][(int) TABLES[t - 1][i] & 255];
  }

  private static final class Crc64 implements Sum {
    private static final java.lang.invoke.VarHandle LONGS = java.lang.invoke.MethodHandles.byteArrayViewVarHandle(long[].class, java.nio.ByteOrder.LITTLE_ENDIAN);
    private long crc = -1;

    public void update(byte[] bytes, int length) {
      long c = crc;
      int i = 0;
      for (; i + 8 <= length; i += 8) {
        c ^= (long) LONGS.get(bytes, i);
        c = TABLES[7][(int) c & 255] ^ TABLES[6][(int) (c >>> 8) & 255] ^ TABLES[5][(int) (c >>> 16) & 255] ^ TABLES[4][(int) (c >>> 24) & 255]
            ^ TABLES[3][(int) (c >>> 32) & 255] ^ TABLES[2][(int) (c >>> 40) & 255] ^ TABLES[1][(int) (c >>> 48) & 255] ^ TABLES[0][(int) (c >>> 56)];
      }
      for (; i < length; i++) c = (c >>> 8) ^ TABLES[0][(int) (c ^ bytes[i]) & 255];
      crc = c;
    }

    public byte[] value() { return ByteBuffer.allocate(8).putLong(~crc).array(); }
  }

  /** CRC de deux morceaux mis bout à bout, à partir de leurs CRC et de la longueur du second, sans relire les données. */
  static byte[] join(String algorithm, byte[] first, byte[] second, long secondLength) {
    int bits = first.length * 8;
    long polynomial = switch (algorithm) {
      case "CRC32" -> 0xEDB88320L;
      case "CRC32C" -> 0x82F63B78L;
      case "CRC64NVME" -> POLYNOMIAL;
      default -> throw Refused.request("Cette empreinte ne se calcule pas sur l'objet entier : " + algorithm);
    };
    // Ajouter un octet nul au message multiplie le CRC par x⁸ ; l'élévation au carré fait le reste.
    long factor = 1L << (bits - 1), square = 1L << (bits - 1 - 8);
    for (long n = secondLength; n != 0; n >>= 1) {
      if ((n & 1) != 0) factor = multiply(factor, square, polynomial, bits);
      square = multiply(square, square, polynomial, bits);
    }
    long joined = multiply(factor, number(first), polynomial, bits) ^ number(second);
    ByteBuffer out = ByteBuffer.allocate(first.length);
    return (bits == 64 ? out.putLong(joined) : out.putInt((int) joined)).array();
  }

  /** Produit de polynômes, bits en ordre inversé, modulo le polynôme du CRC. */
  private static long multiply(long a, long b, long polynomial, int bits) {
    long product = 0;
    for (long m = 1L << (bits - 1); m != 0; m >>>= 1) {
      if ((a & m) != 0) product ^= b;
      b = (b & 1) != 0 ? (b >>> 1) ^ polynomial : b >>> 1;
    }
    return product;
  }

  private static long number(byte[] bytes) { return bytes.length == 8 ? ByteBuffer.wrap(bytes).getLong() : ByteBuffer.wrap(bytes).getInt() & 0xFFFFFFFFL; }
}
