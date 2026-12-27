package fr.sesame.crypto;

import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.time.Instant;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Codes à six chiffres des applications d'authentification (RFC 6238). */
public final class Totp {
  private static final String BASE32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";

  private Totp() {}

  /** Pas de temps du code s'il est bon et postérieur au dernier accepté, sinon -1. */
  public static long match(byte[] secret, String code, Instant now, long lastStep) {
    long current = now.getEpochSecond() / 30, found = -1;
    // Une montre peut retarder ou avancer de trente secondes.
    for (long step = current - 1; step <= current + 1; step++) {
      if (Crypto.same(code(secret, step).getBytes(), code.getBytes()) && step > lastStep) found = step;
    }
    return found;
  }

  public static String code(byte[] secret, long step) {
    try {
      Mac mac = Mac.getInstance("HmacSHA1");
      mac.init(new SecretKeySpec(secret, "HmacSHA1"));
      byte[] h = mac.doFinal(ByteBuffer.allocate(8).putLong(step).array());
      int value = ByteBuffer.wrap(h).getInt(h[h.length - 1] & 15) & Integer.MAX_VALUE;
      return "%06d".formatted(value % 1_000_000);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  public static String base32(byte[] bytes) {
    var out = new StringBuilder();
    int buffer = 0, bits = 0;
    for (byte b : bytes) {
      buffer = buffer << 8 | b & 255;
      for (bits += 8; bits >= 5; bits -= 5) out.append(BASE32.charAt(buffer >> bits - 5 & 31));
      buffer &= (1 << bits) - 1;
    }
    return bits == 0 ? out.toString() : out.append(BASE32.charAt(buffer << 5 - bits & 31)).toString();
  }
}
