package fr.sesame.webauthn;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import fr.sesame.crypto.Crypto;
import java.io.IOException;
import java.math.BigInteger;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.ECFieldFp;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.security.spec.EdECPoint;
import java.security.spec.EdECPublicKeySpec;
import java.security.spec.NamedParameterSpec;
import java.security.spec.RSAPublicKeySpec;
import java.util.List;
import java.util.Map;

/**
 * Vérifications du serveur pour les clés d'accès (WebAuthn niveau 2, § 7.1 et 7.2).
 * L'attestation n'est pas demandée : la marque de l'appareil n'apporte rien ici, et la refuser exclurait des gens.
 */
public final class WebAuthn {
  /** Algorithmes proposés, par préférence : ES256, EdDSA, RS256. */
  public static final List<Integer> ALGORITHMS = List.of(-7, -8, -257);
  private static final int PRESENT = 1, VERIFIED = 4, BACKUP_ELIGIBLE = 8, BACKED_UP = 16, ATTESTED = 64;
  private static final ObjectMapper JSON = new ObjectMapper();

  private final String origin;
  private final String domain;

  /** @param address adresse publique du service : une clé d'accès ne vaut que pour elle, ce qui déjoue l'hameçonnage */
  public WebAuthn(URI address) {
    domain = address.getHost();
    origin = address.getScheme() + "://" + address.getHost() + (address.getPort() < 0 ? "" : ":" + address.getPort());
  }

  public String domain() { return domain; }

  public record Credential(byte[] id, byte[] publicKey, long signCount, boolean synced) {}

  public static final class Rejected extends Exception {
    Rejected(String message) { super(message); }
  }

  public Credential register(byte[] clientData, byte[] attestationObject, String challenge) throws Rejected {
    checkClient(clientData, "webauthn.create", challenge);
    try {
      if (!(Cbor.readMap(ByteBuffer.wrap(attestationObject)).get("authData") instanceof byte[] data)) throw new Rejected("Données d'authentification absentes");
      ByteBuffer in = ByteBuffer.wrap(data);
      int flags = checkAuthenticator(in);
      long count = in.getInt() & 0xffffffffL;
      if ((flags & ATTESTED) == 0) throw new Rejected("Clé absente");
      in.position(in.position() + 16); // modèle de l'appareil, ignoré
      byte[] id = new byte[in.getShort() & 65535];
      if (id.length == 0 || id.length > 1023) throw new Rejected("Identifiant de longueur impossible");
      in.get(id);
      int start = in.position();
      Cbor.read(in);
      byte[] key = java.util.Arrays.copyOfRange(data, start, in.position());
      verifier(key); // refuse dès maintenant une clé inutilisable
      return new Credential(id, key, count, (flags & BACKED_UP) != 0);
    } catch (IllegalArgumentException | java.nio.BufferUnderflowException | GeneralSecurityException e) {
      throw new Rejected("Clé illisible : " + e.getMessage());
    }
  }

  /** @return le nouveau compteur et l'état de synchronisation */
  public Credential authenticate(byte[] clientData, byte[] data, byte[] signature, String challenge, Credential known) throws Rejected {
    checkClient(clientData, "webauthn.get", challenge);
    try {
      ByteBuffer in = ByteBuffer.wrap(data);
      int flags = checkAuthenticator(in);
      long count = in.getInt() & 0xffffffffL;
      Verifier v = verifier(known.publicKey());
      Signature check = Signature.getInstance(v.algorithm());
      check.initVerify(v.key());
      check.update(data);
      check.update(Crypto.sha256(clientData));
      if (!check.verify(signature)) throw new Rejected("Signature fausse");
      // Un compteur qui recule trahit une copie de la clé. Zéro : l'appareil n'en tient pas.
      if ((count != 0 || known.signCount() != 0) && count <= known.signCount()) throw new Rejected("Compteur en recul");
      return new Credential(known.id(), known.publicKey(), count, (flags & BACKED_UP) != 0);
    } catch (IllegalArgumentException | java.nio.BufferUnderflowException | GeneralSecurityException e) {
      throw new Rejected("Réponse illisible : " + e.getMessage());
    }
  }

  private void checkClient(byte[] clientData, String type, String challenge) throws Rejected {
    JsonNode c;
    try {
      c = JSON.readTree(clientData);
    } catch (IOException e) {
      throw new Rejected("Réponse du navigateur illisible");
    }
    if (!type.equals(c.path("type").asText())) throw new Rejected("Type inattendu");
    if (!Crypto.same(challenge.getBytes(StandardCharsets.UTF_8), c.path("challenge").asText().getBytes(StandardCharsets.UTF_8))) throw new Rejected("Défi inattendu");
    if (!origin.equals(c.path("origin").asText()) || c.path("crossOrigin").asBoolean()) throw new Rejected("Origine inattendue : " + c.path("origin").asText());
  }

  private int checkAuthenticator(ByteBuffer in) throws Rejected {
    byte[] site = new byte[32];
    in.get(site);
    if (!Crypto.same(site, Crypto.sha256(domain.getBytes(StandardCharsets.UTF_8)))) throw new Rejected("Clé d'un autre site");
    int flags = in.get();
    if ((flags & PRESENT) == 0) throw new Rejected("Personne devant l'appareil");
    // Empreinte, visage ou code : c'est ce qui fait de la clé une double vérification à elle seule.
    if ((flags & VERIFIED) == 0) throw new Rejected("L'appareil n'a pas vérifié la personne");
    if ((flags & BACKED_UP) != 0 && (flags & BACKUP_ELIGIBLE) == 0) throw new Rejected("Indicateurs contradictoires");
    return flags;
  }

  private record Verifier(PublicKey key, String algorithm) {}

  private static Verifier verifier(byte[] cose) throws GeneralSecurityException {
    Map<Object, Object> m = Cbor.readMap(ByteBuffer.wrap(cose));
    long type = number(m, 1L), algorithm = number(m, 3L);
    if (type == 2 && algorithm == -7 && number(m, -1L) == 1) {
      AlgorithmParameters p = AlgorithmParameters.getInstance("EC");
      p.init(new ECGenParameterSpec("secp256r1"));
      ECParameterSpec curve = p.getParameterSpec(ECParameterSpec.class);
      BigInteger x = new BigInteger(1, bytes(m, -2L)), y = new BigInteger(1, bytes(m, -3L)), prime = ((ECFieldFp) curve.getCurve().getField()).getP();
      BigInteger right = x.pow(3).add(curve.getCurve().getA().multiply(x)).add(curve.getCurve().getB()).mod(prime);
      if (x.compareTo(prime) >= 0 || y.compareTo(prime) >= 0 || !y.multiply(y).mod(prime).equals(right)) throw new IllegalArgumentException("point hors de la courbe");
      return new Verifier(KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(new ECPoint(x, y), curve)), "SHA256withECDSA");
    }
    if (type == 3 && algorithm == -257) {
      BigInteger n = new BigInteger(1, bytes(m, -1L));
      if (n.bitLength() < 2048) throw new IllegalArgumentException("clé RSA trop courte");
      return new Verifier(KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(n, new BigInteger(1, bytes(m, -2L)))), "SHA256withRSA");
    }
    if (type == 1 && algorithm == -8 && number(m, -1L) == 6) {
      byte[] raw = bytes(m, -2L);
      if (raw.length != 32) throw new IllegalArgumentException("clé Ed25519 de longueur impossible");
      byte[] big = new byte[32];
      for (int i = 0; i < 32; i++) big[i] = raw[31 - i];
      boolean odd = (big[0] & 128) != 0;
      big[0] &= 127;
      return new Verifier(KeyFactory.getInstance("Ed25519").generatePublic(new EdECPublicKeySpec(NamedParameterSpec.ED25519, new EdECPoint(odd, new BigInteger(1, big)))), "Ed25519");
    }
    throw new IllegalArgumentException("algorithme non pris en charge");
  }

  private static long number(Map<Object, Object> m, long key) {
    if (m.get(key) instanceof Long n) return n;
    throw new IllegalArgumentException("champ " + key + " absent");
  }

  private static byte[] bytes(Map<Object, Object> m, long key) {
    if (m.get(key) instanceof byte[] b) return b;
    throw new IllegalArgumentException("champ " + key + " absent");
  }
}
