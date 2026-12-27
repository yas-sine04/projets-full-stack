package fr.sesame.oidc;

import fr.sesame.crypto.Crypto;
import fr.sesame.crypto.Crypto.Vault;
import fr.sesame.crypto.Jwt;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.Jdbi;

/**
 * Clés qui signent les jetons, renouvelées toutes seules. Une nouvelle clé est publiée deux jours avant de servir,
 * et l'ancienne reste publiée un jour après : une application qui garde la liste en mémoire n'est jamais prise de court.
 */
public final class SigningKeys {
  static final Duration LIFE = Duration.ofDays(90), NOTICE = Duration.ofDays(2), AFTER = Duration.ofDays(1);
  private static final Duration MEMORY = Duration.ofMinutes(1);

  public record Row(String id, byte[] publicKey, byte[] privateKey, Instant startsAt) {}
  private record Key(String id, RSAPublicKey open, PrivateKey secret, Instant startsAt) {}
  private record Known(List<Key> keys, Instant at) {}

  private final Jdbi db;
  private final Clock clock;
  private final Vault vault;
  private volatile Known known;

  public SigningKeys(Jdbi db, Clock clock, Vault vault) {
    this.db = db;
    this.clock = clock;
    this.vault = vault;
  }

  public void ensure() {
    Instant now = clock.instant();
    boolean changed = db.inTransaction(h -> {
      h.execute("SELECT pg_advisory_xact_lock(7213)");
      var rows = rows(h);
      if (rows.isEmpty()) return add(h, now);
      // Prête deux jours avant la fin de la précédente.
      if (!rows.getLast().startsAt.isAfter(now.minus(LIFE.minus(NOTICE)))) return add(h, now.plus(NOTICE));
      boolean gone = false;
      for (int i = 0; i + 1 < rows.size(); i++) if (rows.get(i + 1).startsAt.isBefore(now.minus(AFTER))) gone |= h.createUpdate("DELETE FROM signing_keys WHERE id = :id").bind("id", rows.get(i).id).execute() > 0;
      return gone;
    });
    if (changed) known = null;
  }

  /** En cas de fuite : tout ce qui a été signé jusqu'ici cesse d'être valable. */
  public void renewNow(Handle h) {
    h.execute("SELECT pg_advisory_xact_lock(7213)");
    h.execute("DELETE FROM signing_keys");
    add(h, clock.instant());
    h.afterCommit(() -> known = null);
  }

  private boolean add(Handle h, Instant starts) {
    try {
      KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
      generator.initialize(2048);
      KeyPair pair = generator.generateKeyPair();
      String id = Crypto.base64(Crypto.random(9));
      h.createUpdate("INSERT INTO signing_keys (id, public_key, private_key, starts_at) VALUES (:id, :public, :private, :starts)")
        .bind("id", id).bind("public", pair.getPublic().getEncoded()).bind("private", vault.seal(pair.getPrivate().getEncoded(), "signature " + id)).bind("starts", starts).execute();
      return true;
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  private static List<Row> rows(Handle h) { return h.createQuery("SELECT id, public_key, private_key, starts_at FROM signing_keys ORDER BY starts_at, id").mapTo(Row.class).list(); }

  private List<Key> keys() {
    Known k = known;
    Instant now = clock.instant();
    if (k != null && !k.at.isBefore(now.minus(MEMORY)) && !k.at.isAfter(now)) return k.keys;
    List<Key> keys = new ArrayList<>();
    try {
      KeyFactory rsa = KeyFactory.getInstance("RSA");
      for (Row r : db.withHandle(SigningKeys::rows))
        keys.add(new Key(r.id, (RSAPublicKey) rsa.generatePublic(new X509EncodedKeySpec(r.publicKey)), rsa.generatePrivate(new PKCS8EncodedKeySpec(vault.open(r.privateKey, "signature " + r.id))), r.startsAt));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
    known = new Known(keys, now);
    return keys;
  }

  public String sign(String type, Map<String, ?> claims) {
    Instant now = clock.instant();
    Key current = null;
    for (Key k : keys()) if (current == null || !k.startsAt.isAfter(now)) current = k;
    return Jwt.sign(type, claims, current.id, current.secret);
  }

  public Optional<Jwt.Read> read(String token) {
    return Jwt.read(token, id -> keys().stream().filter(k -> k.id.equals(id)).<PublicKey>map(Key::open).findFirst().orElse(null));
  }

  public Map<String, Object> published() {
    return Map.of("keys", keys().stream().map(k -> Map.of("kty", "RSA", "use", "sig", "alg", "RS256", "kid", k.id, "n", unsigned(k.open.getModulus()), "e", unsigned(k.open.getPublicExponent()))).toList());
  }

  private static String unsigned(java.math.BigInteger n) {
    byte[] b = n.toByteArray();
    return Crypto.base64(b[0] == 0 ? java.util.Arrays.copyOfRange(b, 1, b.length) : b);
  }
}
