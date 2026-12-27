package fr.sesame.oidc;

import fr.sesame.Core;
import fr.sesame.Events;
import fr.sesame.account.Sessions.Session;
import fr.sesame.crypto.Crypto;
import fr.sesame.oidc.Clients.Client;
import fr.sesame.web.Caller;
import jakarta.ws.rs.core.UriBuilder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jdbi.v3.core.Handle;

/** Demandes des applications, mises de côté pendant que la personne se connecte. */
public final class Requests {
  public enum Kind { LOGIN, LOGOUT }

  public record Request(byte[] hash, String clientId, Kind kind, String redirectUri, List<String> scopes, String state, String nonce, String challenge, List<String> prompt, Long maxAge, String loginHint, Instant createdAt) {}

  private Requests() {}

  static String save(Handle h, Core core, Request r) {
    String token = Crypto.token();
    h.createUpdate("""
      INSERT INTO requests (hash, client_id, kind, redirect_uri, scopes, state, nonce, challenge, prompt, max_age, login_hint, created_at, expires_at)
      VALUES (:hash, :client, :kind, :redirect, :scopes, :state, :nonce, :challenge, :prompt, :maxAge, :hint, :now, :expires)""")
      .bind("hash", Crypto.hash(token)).bind("client", r.clientId).bind("kind", r.kind.name()).bind("redirect", r.redirectUri).bind("scopes", r.scopes.toArray(String[]::new)).bind("state", r.state).bind("nonce", r.nonce)
      .bind("challenge", r.challenge).bind("prompt", r.prompt.toArray(String[]::new)).bind("maxAge", r.maxAge).bind("hint", r.loginHint).bind("now", r.createdAt).bind("expires", r.createdAt.plus(Duration.ofHours(1))).execute();
    return token;
  }

  static Optional<Request> find(Handle h, Core core, Kind kind, String token) {
    return h.createQuery("SELECT hash, client_id, kind, redirect_uri, scopes, state, nonce, challenge, prompt, max_age, login_hint, created_at FROM requests WHERE hash = :hash AND kind = :kind AND expires_at > :now FOR UPDATE")
      .bind("hash", Crypto.hash(token)).bind("kind", kind.name()).bind("now", core.now()).mapTo(Request.class).findOne();
  }

  static void forget(Handle h, Request r) { h.createUpdate("DELETE FROM requests WHERE hash = :hash").bind("hash", r.hash).execute(); }

  static List<String> consented(Handle h, Session s, Client c) {
    return h.createQuery("SELECT unnest(scopes) FROM consents WHERE user_id = :user AND client_id = :client").bind("user", s.userId()).bind("client", c.id()).mapTo(String.class).list();
  }

  static void consent(Handle h, Core core, Session s, Client c, List<String> scopes, Caller from) {
    h.createUpdate("""
      INSERT INTO consents (user_id, client_id, scopes, given_at) VALUES (:user, :client, :scopes, :now)
      ON CONFLICT (user_id, client_id) DO UPDATE SET given_at = :now, scopes = ARRAY(SELECT DISTINCT unnest(consents.scopes || excluded.scopes))""")
      .bind("user", s.userId()).bind("client", c.id()).bind("scopes", scopes.toArray(String[]::new)).bind("now", core.now()).execute();
    Events.add(h, core, Events.Kind.APP_ALLOWED, s.userId(), null, c.id(), from, String.join(" ", scopes));
  }

  /** Adresse de retour avec un code neuf. */
  static String complete(Handle h, Core core, Request r, Session s) {
    var grant = Grants.create(h, core, s, r.clientId, r.scopes, r.nonce);
    return back(core, r, Map.of("code", Grants.code(h, core, grant, r.redirectUri, r.challenge)));
  }

  static String refuse(Core core, Request r, String error, String description) { return back(core, r, Map.of("error", error, "error_description", description)); }

  private static String back(Core core, Request r, Map<String, String> values) {
    var all = new java.util.LinkedHashMap<>(values);
    if (r.state != null) all.put("state", r.state);
    // « iss » permet à l'application de savoir qui répond (RFC 9207).
    if (r.kind == Kind.LOGIN) all.put("iss", core.address().toString());
    return with(r.redirectUri, all);
  }

  static String with(String address, Map<String, String> values) {
    var out = new StringBuilder(address);
    values.forEach((k, v) -> out.append(out.indexOf("?") < 0 ? '?' : '&').append(k).append('=').append(URLEncoder.encode(v, StandardCharsets.UTF_8).replace("+", "%20")));
    return out.toString();
  }

  static java.net.URI page(Core core, String path, Map<String, String> values) { return UriBuilder.fromUri(with(core.address() + path, values)).build(); }
}
