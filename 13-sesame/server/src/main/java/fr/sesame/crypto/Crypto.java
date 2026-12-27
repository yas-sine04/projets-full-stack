package fr.sesame.crypto;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

public final class Crypto {
  private static final SecureRandom RANDOM = new SecureRandom();
  private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();

  private Crypto() {}

  public static byte[] random(int length) {
    byte[] bytes = new byte[length];
    RANDOM.nextBytes(bytes);
    return bytes;
  }

  public static int below(int bound) { return RANDOM.nextInt(bound); }

  /** Secret impossible à deviner (256 bits). Seule son empreinte est gardée en base. */
  public static String token() { return base64(random(32)); }

  public static String base64(byte[] bytes) { return ENCODER.encodeToString(bytes); }

  /** @throws IllegalArgumentException si le texte n'est pas du base64url */
  public static byte[] unbase64(String text) { return Base64.getUrlDecoder().decode(text); }

  public static byte[] sha256(byte[]... parts) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      for (byte[] p : parts) digest.update(p);
      return digest.digest();
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  /** Les jetons sont déjà aléatoires : une empreinte simple suffit, contrairement aux mots de passe. */
  public static byte[] hash(String token) { return sha256(token.getBytes(StandardCharsets.UTF_8)); }

  public static boolean same(byte[] a, byte[] b) { return MessageDigest.isEqual(a, b); }

  /** Chiffre ce qui doit pouvoir être relu. Le contexte empêche de replacer une valeur ailleurs dans la base. */
  public static final class Vault {
    private final SecretKeySpec key;

    public Vault(byte[] key) {
      if (key.length != 32) throw new IllegalArgumentException("SESAME_KEY doit faire 32 octets, écrits en base64 (openssl rand -base64 32).");
      this.key = new SecretKeySpec(key, "AES");
    }

    public byte[] seal(byte[] clear, String context) {
      byte[] nonce = random(12);
      return ByteBuffer.allocate(12 + clear.length + 16).put(nonce).put(run(Cipher.ENCRYPT_MODE, nonce, clear, 0, context)).array();
    }

    public byte[] open(byte[] sealed, String context) {
      return run(Cipher.DECRYPT_MODE, java.util.Arrays.copyOf(sealed, 12), sealed, 12, context);
    }

    private byte[] run(int mode, byte[] nonce, byte[] input, int from, String context) {
      try {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, key, new GCMParameterSpec(128, nonce));
        cipher.updateAAD(context.getBytes(StandardCharsets.UTF_8));
        return cipher.doFinal(input, from, input.length - from);
      } catch (GeneralSecurityException e) {
        throw new IllegalStateException("Déchiffrement impossible : SESAME_KEY a-t-elle changé ?", e);
      }
    }
  }
}
