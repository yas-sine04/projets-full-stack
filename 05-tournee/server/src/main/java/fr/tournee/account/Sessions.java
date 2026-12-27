package fr.tournee.account;

import fr.tournee.Db;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

@ApplicationScoped
class Sessions {
  static final int DAYS = 14;
  private static final SecureRandom RANDOM = new SecureRandom();
  private final Db db;

  Sessions(Db db) {
    this.db = db;
  }

  String open(long accountId) {
    byte[] bytes = new byte[32];
    RANDOM.nextBytes(bytes);
    var token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    db.update("INSERT INTO session (token_hash, account_id, expires_at) VALUES (?, ?, now() + make_interval(days => ?))", digest(token), accountId, DAYS);
    return token;
  }

  void load(String token, CurrentAccount into) {
    db.query("SELECT a.id, a.email FROM session s JOIN account a ON a.id = s.account_id WHERE s.token_hash = ? AND s.expires_at > now()", row -> {
      into.set(row.getLong(1), row.getString(2));
      return null;
    }, digest(token));
  }

  void close(String token) {
    db.update("DELETE FROM session WHERE token_hash = ?", digest(token));
  }

  @Scheduled(every = "1h")
  void purge() {
    db.update("DELETE FROM session WHERE expires_at <= now()");
  }

  private static byte[] digest(String token) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
