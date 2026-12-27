package fr.sesame.oidc;

import fr.sesame.Core;
import fr.sesame.account.Sessions.Session;
import fr.sesame.account.Users;
import fr.sesame.account.Users.User;
import fr.sesame.crypto.Crypto;
import fr.sesame.oidc.Clients.Client;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jdbi.v3.core.Handle;

/** Accès donnés aux applications, et les jetons qui en découlent. */
public final class Grants {
  static final Duration CODE = Duration.ofSeconds(60), ACCESS = Duration.ofMinutes(10), REFRESH = Duration.ofDays(30);

  public record Grant(UUID id, UUID userId, String clientId, UUID sessionId, List<String> scopes, List<String> methods, Instant authenticatedAt, String nonce) {}
  public record Code(UUID grantId, String redirectUri, String challenge, Instant expiresAt, Instant usedAt) {}
  public record Refresh(UUID grantId, Instant expiresAt, Instant usedAt) {}
  public record Device(byte[] hash, String userCode, String clientId, List<String> scopes, State state, UUID grantId, Instant polledAt, Instant expiresAt) {
    public enum State { PENDING, ALLOWED, DENIED }
  }

  private Grants() {}

  static UUID create(Handle h, Core core, Session s, String client, List<String> scopes, String nonce) {
    UUID id = UUID.randomUUID();
    h.createUpdate("INSERT INTO grants (id, user_id, client_id, session_id, scopes, methods, authenticated_at, nonce, created_at, used_at) VALUES (:id, :user, :client, :session, :scopes, :methods, :auth, :nonce, :now, :now)")
      .bind("id", id).bind("user", s.userId()).bind("client", client).bind("session", s.id()).bind("scopes", scopes.toArray(String[]::new)).bind("methods", s.methods().toArray(String[]::new)).bind("auth", s.authenticatedAt()).bind("nonce", nonce).bind("now", core.now()).execute();
    return id;
  }

  static String code(Handle h, Core core, UUID grant, String redirect, String challenge) {
    String code = Crypto.token();
    h.createUpdate("INSERT INTO codes (hash, grant_id, redirect_uri, challenge, expires_at) VALUES (:hash, :grant, :redirect, :challenge, :expires)").bind("hash", Crypto.hash(code)).bind("grant", grant).bind("redirect", redirect).bind("challenge", challenge).bind("expires", core.now().plus(CODE)).execute();
    return code;
  }

  static Grant get(Handle h, UUID id) { return h.createQuery("SELECT id, user_id, client_id, session_id, scopes, methods, authenticated_at, nonce FROM grants WHERE id = :id").bind("id", id).mapTo(Grant.class).findOne().orElse(null); }

  static void delete(Handle h, UUID id) { h.createUpdate("DELETE FROM grants WHERE id = :id").bind("id", id).execute(); }

  /** Jetons d'un accès, ou null si la personne ou l'application n'y a plus droit. */
  static Map<String, Object> tokens(Handle h, Core core, Grant g, Client c, List<String> scopes, boolean first) {
    User user = Users.byId(h, g.userId).orElse(null);
    if (user == null || user.disabled() || !Clients.open(h, c, user.id())) return null;
    Instant now = core.now();
    Map<String, Object> out = new LinkedHashMap<>();
    String access = access(core, c, g.userId.toString(), g.id, scopes, now);
    out.put("access_token", access);
    out.put("token_type", "Bearer");
    out.put("expires_in", ACCESS.toSeconds());
    out.put("scope", String.join(" ", scopes));
    if (scopes.contains("openid")) out.put("id_token", identity(core, g, c, user, scopes, access, first, now));
    if (g.scopes.contains("offline_access")) {
      String refresh = Crypto.token();
      h.createUpdate("INSERT INTO refresh_tokens (hash, grant_id, expires_at) VALUES (:hash, :grant, :expires)").bind("hash", Crypto.hash(refresh)).bind("grant", g.id).bind("expires", now.plus(REFRESH)).execute();
      out.put("refresh_token", refresh);
    }
    h.createUpdate("UPDATE grants SET used_at = :now WHERE id = :id").bind("now", now).bind("id", g.id).execute();
    return out;
  }

  /** Jeton d'accès au format de la RFC 9068, vérifiable par une API sans appeler Sésame. */
  static String access(Core core, Client c, String subject, UUID grant, List<String> scopes, Instant now) {
    Map<String, Object> claims = new LinkedHashMap<>();
    claims.put("iss", core.address().toString());
    claims.put("sub", subject);
    claims.put("aud", c.audience() == null ? core.address().toString() : c.audience());
    claims.put("client_id", c.id());
    claims.put("scope", String.join(" ", scopes));
    claims.put("iat", now.getEpochSecond());
    claims.put("exp", now.plus(ACCESS).getEpochSecond());
    claims.put("jti", Crypto.base64(Crypto.random(16)));
    if (grant != null) claims.put("grant", grant.toString());
    return core.keys().sign("at+jwt", claims);
  }

  private static String identity(Core core, Grant g, Client c, User user, List<String> scopes, String access, boolean first, Instant now) {
    Map<String, Object> claims = new LinkedHashMap<>();
    claims.put("iss", core.address().toString());
    claims.put("aud", c.id());
    claims.putAll(about(user, scopes));
    claims.put("iat", now.getEpochSecond());
    claims.put("exp", now.plus(ACCESS).getEpochSecond());
    claims.put("auth_time", g.authenticatedAt.getEpochSecond());
    claims.put("amr", g.methods);
    if (g.sessionId != null) claims.put("sid", g.sessionId.toString());
    if (first && g.nonce != null) claims.put("nonce", g.nonce);
    claims.put("at_hash", Crypto.base64(java.util.Arrays.copyOf(Crypto.hash(access), 16)));
    return core.keys().sign("JWT", claims);
  }

  static Map<String, Object> about(User u, List<String> scopes) {
    Map<String, Object> claims = new LinkedHashMap<>();
    claims.put("sub", u.id().toString());
    if (scopes.contains("profile")) claims.put("name", u.name());
    if (scopes.contains("email")) {
      claims.put("email", u.email());
      claims.put("email_verified", true); // seule l'administration écrit les adresses, et elle en répond
    }
    if (scopes.contains("groups")) claims.put("groups", u.groups());
    return claims;
  }
}
