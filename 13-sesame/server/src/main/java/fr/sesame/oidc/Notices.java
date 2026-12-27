package fr.sesame.oidc;

import fr.sesame.Core;
import fr.sesame.crypto.Crypto;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Prévient les applications qu'une session est finie (OpenID Connect Back-Channel Logout). */
public final class Notices implements AutoCloseable {
  private static final Logger LOG = LoggerFactory.getLogger(Notices.class);
  private static final int ATTEMPTS = 10;

  public record Notice(UUID id, String clientId, UUID userId, UUID sessionId, int attempts, String noticeUri) {}

  private final Core core;
  private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build();

  public Notices(Core core) { this.core = core; }

  public void sendQuietly() {
    try {
      while (send() == 20) { }
    } catch (RuntimeException e) {
      LOG.warn("Annonce des déconnexions : {}", e.toString());
    }
  }

  /** Réserve d'abord, en repoussant l'essai suivant : un autre serveur, ou un arrêt brutal, ne perd ni ne double l'annonce outre mesure. */
  int send() {
    Instant now = core.now();
    List<Notice> batch = core.db().inTransaction(h -> h.createQuery("""
      UPDATE notices n SET attempts = attempts + 1, next_at = CAST(:now AS timestamptz) + interval '30 seconds' * power(2, attempts)
      FROM clients c WHERE c.id = n.client_id AND n.id IN (SELECT id FROM notices WHERE next_at <= :now ORDER BY next_at LIMIT 20 FOR UPDATE SKIP LOCKED)
      RETURNING n.id, n.client_id, n.user_id, n.session_id, n.attempts, c.notice_uri""").bind("now", now).mapTo(Notice.class).list());
    var sent = batch.stream().map(n -> {
      if (n.noticeUri == null) return java.util.concurrent.CompletableFuture.completedFuture(null).thenRun(() -> done(n));
      return http.sendAsync(HttpRequest.newBuilder(URI.create(n.noticeUri)).timeout(Duration.ofSeconds(10)).header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString("logout_token=" + token(n, now))).build(), HttpResponse.BodyHandlers.discarding())
        .handle((r, e) -> {
          if (e == null && r.statusCode() / 100 == 2) done(n);
          else if (n.attempts >= ATTEMPTS) { LOG.warn("{} n'a pas pu être prévenue d'une déconnexion", n.clientId); done(n); }
          return null;
        }).thenRun(() -> { });
    }).toList();
    sent.forEach(f -> f.join());
    return batch.size();
  }

  private void done(Notice n) { core.db().useHandle(h -> h.createUpdate("DELETE FROM notices WHERE id = :id").bind("id", n.id).execute()); }

  private String token(Notice n, Instant now) {
    return core.keys().sign("logout+jwt", Map.of("iss", core.address().toString(), "aud", n.clientId, "sub", n.userId.toString(), "sid", n.sessionId.toString(), "iat", now.getEpochSecond(), "exp", now.plusSeconds(120).getEpochSecond(),
      "jti", Crypto.base64(Crypto.random(16)), "events", Map.of("http://schemas.openid.net/event/backchannel-logout", Map.of())));
  }

  @Override
  public void close() { http.shutdownNow(); }
}
