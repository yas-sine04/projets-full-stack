package fr.sesame.webauthn;

import fr.sesame.crypto.Crypto;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.EdECPublicKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Un appareil imaginaire, écrit d'après la norme et sans rien reprendre du code vérifié. */
public final class Device {
  public final byte[] id = Crypto.random(32);
  private final KeyPair pair;
  private final int algorithm;
  public String origin, domain = "localhost", crossOrigin = "false";
  public int flags = 1 | 4;
  public long count;

  public Device(int algorithm, String origin) {
    this.algorithm = algorithm;
    this.origin = origin;
    try {
      KeyPairGenerator g = KeyPairGenerator.getInstance(switch (algorithm) { case -7 -> "EC"; case -257 -> "RSA"; default -> "Ed25519"; });
      if (algorithm == -7) g.initialize(new ECGenParameterSpec("secp256r1"));
      if (algorithm == -257) g.initialize(2048);
      pair = g.generateKeyPair();
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  public record Response(byte[] clientData, byte[] data, byte[] signature) {}

  private byte[] client(String type, String challenge) {
    return "{\"type\":\"%s\",\"challenge\":\"%s\",\"origin\":\"%s\",\"crossOrigin\":%s}".formatted(type, challenge, origin, crossOrigin).getBytes(StandardCharsets.UTF_8);
  }

  private ByteBuffer head(int size, int extra) {
    return ByteBuffer.allocate(size).put(Crypto.sha256(domain.getBytes(StandardCharsets.UTF_8))).put((byte) (flags | extra)).putInt((int) count);
  }

  /** data : l'objet d'attestation. */
  public Response create(String challenge) {
    byte[] key = cbor(publicKey());
    byte[] data = head(37 + 18 + id.length + key.length, 64).put(new byte[16]).putShort((short) id.length).put(id).put(key).array();
    Map<Object, Object> attestation = new LinkedHashMap<>();
    attestation.put("fmt", "none");
    attestation.put("attStmt", Map.of());
    attestation.put("authData", data);
    return new Response(client("webauthn.create", challenge), cbor(attestation), null);
  }

  public Response get(String challenge) {
    count++;
    byte[] client = client("webauthn.get", challenge), data = head(37, 0).array();
    try {
      Signature s = Signature.getInstance(switch (algorithm) { case -7 -> "SHA256withECDSA"; case -257 -> "SHA256withRSA"; default -> "Ed25519"; });
      s.initSign(pair.getPrivate());
      s.update(data);
      s.update(Crypto.sha256(client));
      return new Response(client, data, s.sign());
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  Map<Object, Object> publicKey() {
    Map<Object, Object> m = new LinkedHashMap<>();
    switch (pair.getPublic()) {
      case ECPublicKey k -> { m.put(1, 2); m.put(3, -7); m.put(-1, 1); m.put(-2, fixed(k.getW().getAffineX(), 32)); m.put(-3, fixed(k.getW().getAffineY(), 32)); }
      case RSAPublicKey k -> { m.put(1, 3); m.put(3, -257); m.put(-1, fixed(k.getModulus(), 256)); m.put(-2, new byte[] {1, 0, 1}); }
      case EdECPublicKey k -> {
        byte[] big = fixed(k.getPoint().getY(), 32), little = new byte[32];
        for (int i = 0; i < 32; i++) little[i] = big[31 - i];
        if (k.getPoint().isXOdd()) little[31] |= (byte) 128;
        m.put(1, 1); m.put(3, -8); m.put(-1, 6); m.put(-2, little);
      }
      default -> throw new IllegalStateException();
    }
    return m;
  }

  private static byte[] fixed(BigInteger n, int length) {
    byte[] raw = n.toByteArray(), out = new byte[length];
    int copied = Math.min(length, raw.length);
    System.arraycopy(raw, raw.length - copied, out, length - copied, copied);
    return out;
  }

  static byte[] cbor(Object o) {
    var out = new ByteArrayOutputStream();
    write(out, o);
    return out.toByteArray();
  }

  private static void write(ByteArrayOutputStream out, Object o) {
    switch (o) {
      case Integer i when i >= 0 -> head(out, 0, i);
      case Integer i -> head(out, 1, -1 - i);
      case byte[] b -> { head(out, 2, b.length); out.writeBytes(b); }
      case String s -> { byte[] b = s.getBytes(StandardCharsets.UTF_8); head(out, 3, b.length); out.writeBytes(b); }
      case List<?> l -> { head(out, 4, l.size()); l.forEach(x -> write(out, x)); }
      case Map<?, ?> m -> { head(out, 5, m.size()); m.forEach((k, v) -> { write(out, k); write(out, v); }); }
      default -> throw new IllegalArgumentException(o.toString());
    }
  }

  private static void head(ByteArrayOutputStream out, int major, int n) {
    if (n < 24) out.write(major << 5 | n);
    else if (n < 256) { out.write(major << 5 | 24); out.write(n); }
    else { out.write(major << 5 | 25); out.write(n >> 8); out.write(n); }
  }
}
