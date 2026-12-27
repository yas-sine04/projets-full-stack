package fr.sesame.account;

import fr.sesame.Core;
import fr.sesame.crypto.Crypto;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.jdbi.v3.core.Handle;

/** Secrets à usage unique. */
public final class Tickets {
  public enum Purpose { LINK, SECOND, PASSKEY_LOGIN, PASSKEY_ADD }

  public record Ticket(Purpose purpose, UUID userId, Instant expiresAt) {}

  private Tickets() {}

  static String create(Handle h, Core core, Purpose purpose, UUID user, Duration life) {
    String token = Crypto.token();
    h.createUpdate("INSERT INTO tickets (hash, purpose, user_id, expires_at) VALUES (:hash, :purpose, :user, :expires)").bind("hash", Crypto.hash(token)).bind("purpose", purpose.name()).bind("user", user).bind("expires", core.now().plus(life)).execute();
    return token;
  }

  static Optional<Ticket> look(Handle h, Core core, Purpose purpose, String token) {
    if (token == null) return Optional.empty();
    return h.createQuery("SELECT purpose, user_id, expires_at FROM tickets WHERE hash = :hash AND purpose = :purpose AND expires_at > :now").bind("hash", Crypto.hash(token)).bind("purpose", purpose.name()).bind("now", core.now()).mapTo(Ticket.class).findOne();
  }

  /** Lit et détruit d'un seul geste : deux demandes simultanées ne peuvent pas s'en servir toutes les deux. */
  static Optional<Ticket> take(Handle h, Core core, Purpose purpose, String token) {
    if (token == null) return Optional.empty();
    return h.createQuery("DELETE FROM tickets WHERE hash = :hash AND purpose = :purpose AND expires_at > :now RETURNING purpose, user_id, expires_at").bind("hash", Crypto.hash(token)).bind("purpose", purpose.name()).bind("now", core.now()).mapTo(Ticket.class).findOne();
  }
}
