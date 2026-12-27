package fr.sesame.account;

import fr.sesame.Core;
import fr.sesame.Events;
import fr.sesame.crypto.Crypto;
import fr.sesame.web.Caller;
import fr.sesame.web.Problem;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jdbi.v3.core.Handle;

public final class Sessions {
  public static final Duration IDLE = Duration.ofDays(7), MAXIMUM = Duration.ofDays(30);
  /** Âge maximal de la connexion pour toucher aux moyens de connexion ou à l'administration. */
  static final Duration FRESH = Duration.ofMinutes(15);

  /** methods : valeurs « amr » de la RFC 8176. « mfa » : la personne a prouvé son identité de deux façons. */
  public record Session(UUID id, UUID userId, String name, String email, boolean admin, boolean second, List<String> methods, Instant createdAt, Instant authenticatedAt, Instant seenAt, String ip, String agent) {
    public boolean strong() { return methods.contains("mfa"); }
  }

  private static final String SELECT = """
    SELECT s.id, s.user_id, u.name, u.email, u.admin, s.methods, s.created_at, s.authenticated_at, s.seen_at, s.ip, s.agent,
      (EXISTS (SELECT 1 FROM totp t WHERE t.user_id = u.id AND t.confirmed) OR EXISTS (SELECT 1 FROM passkeys p WHERE p.user_id = u.id)) AS second
    FROM sessions s JOIN users u ON u.id = s.user_id AND NOT u.disabled WHERE\s""";

  private Sessions() {}

  public static Optional<Session> find(Core core, Caller from) {
    if (from.cookie() == null || from.cookie().isEmpty()) return Optional.empty();
    Instant now = core.now();
    return core.db().withHandle(h -> {
      var found = h.createQuery(SELECT + "s.hash = :hash AND s.seen_at > :idle AND s.created_at > :old").bind("hash", Crypto.hash(from.cookie())).bind("idle", now.minus(IDLE)).bind("old", now.minus(MAXIMUM)).mapTo(Session.class).findOne();
      if (found.isPresent() && found.get().seenAt.isBefore(now.minusSeconds(60))) h.createUpdate("UPDATE sessions SET seen_at = :now, ip = :ip WHERE id = :id").bind("now", now).bind("ip", from.ip()).bind("id", found.get().id).execute();
      return found;
    });
  }

  static Session required(Core core, Caller from) {
    return find(core, from).orElseThrow(() -> new Problem(401, "SIGNED_OUT", "Connectez-vous pour continuer."));
  }

  /** Pour les gestes sensibles : connexion récente, et complète si la personne a un second moyen. Un mot de passe volé ne suffit donc pas à ajouter sa propre clé. */
  static Session sensitive(Core core, Caller from) {
    Session s = required(core, from);
    if (s.authenticatedAt.isBefore(core.now().minus(FRESH)) || s.second && !s.strong()) throw new Problem(403, "CONFIRM", "Confirmez votre identité pour continuer.");
    return s;
  }

  static List<Session> of(Handle h, Core core, UUID user) {
    Instant now = core.now();
    return h.createQuery(SELECT + "s.user_id = :user AND s.seen_at > :idle AND s.created_at > :old ORDER BY s.seen_at DESC").bind("user", user).bind("idle", now.minus(IDLE)).bind("old", now.minus(MAXIMUM)).mapTo(Session.class).list();
  }

  /**
   * Ouvre une session, ou confirme celle du même compte, qui garde alors son numéro : les applications ouvertes restent liées à elle.
   * Le cookie change dans tous les cas, pour qu'un cookie posé d'avance ne donne accès à rien.
   */
  static String open(Handle h, Core core, UUID user, List<String> methods, Caller from) {
    Instant now = core.now();
    String token = Crypto.token();
    record Old(UUID id, UUID userId) {}
    var old = from.cookie() == null ? Optional.<Old>empty() : h.createQuery("SELECT id, user_id FROM sessions WHERE hash = :hash FOR UPDATE").bind("hash", Crypto.hash(from.cookie())).map((r, c) -> new Old(r.getObject(1, UUID.class), r.getObject(2, UUID.class))).findOne();
    boolean same = old.isPresent() && old.get().userId.equals(user);
    if (old.isPresent() && !same) end(h, now, List.of(old.get().id));
    var statement = h.createUpdate(same
      ? "UPDATE sessions SET hash = :hash, methods = :methods, authenticated_at = :now, seen_at = :now, ip = :ip, agent = :agent WHERE id = :id"
      : "INSERT INTO sessions (id, hash, user_id, methods, created_at, authenticated_at, seen_at, ip, agent) VALUES (:id, :hash, :user, :methods, :now, :now, :now, :ip, :agent)");
    if (!same) statement.bind("user", user);
    statement.bind("id", same ? old.get().id : UUID.randomUUID()).bind("hash", Crypto.hash(token)).bind("methods", methods.toArray(String[]::new)).bind("now", now).bind("ip", from.ip()).bind("agent", from.agent()).execute();
    Events.add(h, core, Events.Kind.LOGIN, user, null, null, from, String.join(" ", methods));
    return token;
  }

  /** Termine des sessions, coupe les accès qui en dépendent, et prévoit de prévenir les applications. */
  public static void end(Handle h, Instant now, Collection<UUID> ids) {
    if (ids.isEmpty()) return;
    UUID[] all = ids.toArray(UUID[]::new);
    h.createUpdate("""
      INSERT INTO notices (id, client_id, user_id, session_id, next_at)
      SELECT gen_random_uuid(), g.client_id, g.user_id, g.session_id, :now FROM (SELECT DISTINCT client_id, user_id, session_id FROM grants WHERE session_id = ANY(:ids)) g JOIN clients c ON c.id = g.client_id AND c.notice_uri IS NOT NULL""").bind("now", now).bind("ids", all).execute();
    h.createUpdate("DELETE FROM grants WHERE session_id = ANY(:ids) AND NOT 'offline_access' = ANY(scopes)").bind("ids", all).execute();
    h.createUpdate("DELETE FROM sessions WHERE id = ANY(:ids)").bind("ids", all).execute();
  }

  static List<UUID> ids(Handle h, UUID user) { return h.createQuery("SELECT id FROM sessions WHERE user_id = :user FOR UPDATE").bind("user", user).mapTo(UUID.class).list(); }

  /** Coupe tout : sessions, applications, accès hors connexion. */
  static void endEverything(Handle h, Instant now, UUID user) {
    end(h, now, ids(h, user));
    h.createUpdate("DELETE FROM grants WHERE user_id = :user").bind("user", user).execute();
  }
}
