package fr.sesame.oidc;

import com.fasterxml.jackson.databind.JsonNode;
import fr.sesame.Core;
import fr.sesame.Events;
import fr.sesame.account.Users;
import fr.sesame.crypto.Crypto;
import fr.sesame.oidc.Clients.Client;
import fr.sesame.oidc.Grants.Code;
import fr.sesame.oidc.Grants.Device;
import fr.sesame.oidc.Grants.Grant;
import fr.sesame.oidc.Grants.Refresh;
import fr.sesame.web.Caller;
import fr.sesame.web.Problem.OAuth;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.Response;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jdbi.v3.core.Handle;

/** Ce que les applications appellent directement, sans navigateur. */
@Path("/oauth")
@Produces(MediaType.APPLICATION_JSON)
public final class TokenResource {
  static final String DEVICE = "urn:ietf:params:oauth:grant-type:device_code";
  private static final String FORM = MediaType.APPLICATION_FORM_URLENCODED, CONSONANTS = "BCDFGHJKLMNPQRSTVWXZ";
  /** Une réponse perdue en route peut être redemandée dans ce délai avec le même jeton. */
  static final Duration RETRY = Duration.ofSeconds(10);
  private static final int INTERVAL = 5;
  private final Core core;

  public TokenResource(Core core) { this.core = core; }

  @GET @Path("keys")
  public Response keys() { return Response.ok(core.keys().published()).header("Cache-Control", "public, max-age=300").build(); }

  /** Résultat gardé jusqu'à la fin de la transaction : couper un accès volé doit être enregistré même si la réponse est un refus. */
  private record Outcome(Map<String, Object> tokens, String error, String message) {
    static Outcome refused(String error, String message) { return new Outcome(null, error, message); }
    static Outcome gone(String message) { return refused("invalid_grant", message); }
    static Outcome of(Map<String, Object> tokens) { return tokens == null ? gone("Ce compte n'a plus accès à l'application.") : new Outcome(tokens, null, null); }
  }

  @POST @Path("token") @Consumes(FORM)
  public Map<String, Object> token(@HeaderParam("Authorization") String authorization, MultivaluedMap<String, String> form, @Context HttpServletRequest http) {
    Client client = client(authorization, form);
    Caller from = Caller.of(core, http);
    String type = required(form, "grant_type");
    Outcome o = core.db().inTransaction(h -> switch (type) {
      case "authorization_code" -> code(h, client, form, from);
      case "refresh_token" -> refresh(h, client, form, from);
      case "client_credentials" -> client.service() && client.secret() != null ? service(client) : Outcome.refused("unauthorized_client", "Cette application n'agit pas en son propre nom.");
      case DEVICE -> device(h, client, form);
      default -> Outcome.refused("unsupported_grant_type", "grant_type inconnu.");
    });
    if (o.error != null) throw new OAuth(400, o.error, o.message);
    return o.tokens;
  }

  private Outcome code(Handle h, Client client, MultivaluedMap<String, String> form, Caller from) {
    byte[] hash = Crypto.hash(required(form, "code"));
    Code code = h.createQuery("SELECT grant_id, redirect_uri, challenge, expires_at, used_at FROM codes WHERE hash = :hash FOR UPDATE").bind("hash", hash).mapTo(Code.class).findOne().orElse(null);
    Grant grant = code == null ? null : Grants.get(h, code.grantId());
    if (grant == null || !grant.clientId().equals(client.id())) return Outcome.gone("Code inconnu.");
    if (code.usedAt() != null) return replayed(h, grant, from, "code");
    if (!code.expiresAt().isAfter(core.now())) return Outcome.gone("Code expiré.");
    if (!code.redirectUri().equals(form.getFirst("redirect_uri"))) return Outcome.gone("redirect_uri diffère de la demande.");
    String verifier = form.getFirst("code_verifier");
    // Un vérificateur envoyé sans défi au départ trahit une demande modifiée en chemin (RFC 9700, § 4.8.2).
    if (code.challenge() == null ? verifier != null : verifier == null || !verifier.matches("[A-Za-z0-9._~-]{43,128}") || !code.challenge().equals(Crypto.base64(Crypto.sha256(verifier.getBytes(StandardCharsets.US_ASCII))))) return Outcome.gone("code_verifier incorrect.");
    h.createUpdate("UPDATE codes SET used_at = :now WHERE hash = :hash").bind("now", core.now()).bind("hash", hash).execute();
    return Outcome.of(Grants.tokens(h, core, grant, client, grant.scopes(), true));
  }

  private Outcome refresh(Handle h, Client client, MultivaluedMap<String, String> form, Caller from) {
    byte[] hash = Crypto.hash(required(form, "refresh_token"));
    Refresh token = h.createQuery("SELECT grant_id, expires_at, used_at FROM refresh_tokens WHERE hash = :hash FOR UPDATE").bind("hash", hash).mapTo(Refresh.class).findOne().orElse(null);
    Grant grant = token == null ? null : Grants.get(h, token.grantId());
    if (grant == null || !grant.clientId().equals(client.id())) return Outcome.gone("Jeton inconnu ou accès retiré.");
    Instant now = core.now();
    if (!token.expiresAt().isAfter(now)) return Outcome.gone("Jeton expiré.");
    if (token.usedAt() != null && token.usedAt().isBefore(now.minus(RETRY))) return replayed(h, grant, from, "refresh_token");
    List<String> scopes = form.getFirst("scope") == null ? grant.scopes() : Scopes.parse(form.getFirst("scope"));
    if (scopes.isEmpty() || !grant.scopes().containsAll(scopes)) return Outcome.refused("invalid_scope", "Ces droits n'ont pas été accordés.");
    h.createUpdate("UPDATE refresh_tokens SET used_at = coalesce(used_at, :now) WHERE hash = :hash").bind("now", now).bind("hash", hash).execute();
    return Outcome.of(Grants.tokens(h, core, grant, client, scopes, false));
  }

  /** Un secret à usage unique revient : quelqu'un l'a copié. Impossible de savoir qui est honnête, donc tout l'accès est coupé. */
  private Outcome replayed(Handle h, Grant grant, Caller from, String what) {
    Grants.delete(h, grant.id());
    Events.add(h, core, Events.Kind.TOKEN_REPLAYED, grant.userId(), null, grant.clientId(), from, what);
    return Outcome.gone("Déjà utilisé : l'accès a été retiré par précaution.");
  }

  private Outcome service(Client client) {
    return new Outcome(Map.of("access_token", Grants.access(core, client, client.id(), null, List.of(), core.now()), "token_type", "Bearer", "expires_in", Grants.ACCESS.toSeconds()), null, null);
  }

  @POST @Path("device") @Consumes(FORM)
  public Map<String, Object> askDevice(@HeaderParam("Authorization") String authorization, MultivaluedMap<String, String> form) {
    Client client = client(authorization, form);
    if (!client.device()) throw new OAuth(400, "unauthorized_client", "Cette application n'utilise pas la connexion par code.");
    List<String> scopes = Scopes.parse(form.getFirst("scope"));
    if (scopes.isEmpty()) throw new OAuth(400, "invalid_scope", "Aucun droit connu n'est demandé.");
    String secret = Crypto.token();
    String code = core.db().withHandle(h -> {
      while (true) {
        var c = new StringBuilder();
        // Des consonnes seules : ni mot malheureux, ni confusion entre O et 0.
        for (int i = 0; i < 8; i++) { if (i == 4) c.append('-'); c.append(CONSONANTS.charAt(Crypto.below(CONSONANTS.length()))); }
        if (h.createUpdate("INSERT INTO devices (hash, user_code, client_id, scopes, expires_at) VALUES (:hash, :code, :client, :scopes, :expires) ON CONFLICT (user_code) DO NOTHING").bind("hash", Crypto.hash(secret)).bind("code", c.toString()).bind("client", client.id()).bind("scopes", scopes.toArray(String[]::new)).bind("expires", core.now().plus(Duration.ofMinutes(15))).execute() > 0) return c.toString();
      }
    });
    String page = core.address() + "/appareil";
    return Map.of("device_code", secret, "user_code", code, "verification_uri", page, "verification_uri_complete", page + "?code=" + code, "expires_in", 900, "interval", INTERVAL);
  }

  private Outcome device(Handle h, Client client, MultivaluedMap<String, String> form) {
    Device d = h.createQuery("SELECT * FROM devices WHERE hash = :hash FOR UPDATE").bind("hash", Crypto.hash(required(form, "device_code"))).mapTo(Device.class).findOne().orElse(null);
    if (d == null || !d.clientId().equals(client.id())) return Outcome.gone("Code inconnu ou déjà utilisé.");
    Instant now = core.now();
    if (!d.expiresAt().isAfter(now)) return Outcome.refused("expired_token", "Le code a expiré.");
    if (d.state() == Device.State.DENIED) return Outcome.refused("access_denied", "La personne a refusé.");
    if (d.state() == Device.State.PENDING) {
      h.createUpdate("UPDATE devices SET polled_at = :now WHERE hash = :hash").bind("now", now).bind("hash", d.hash()).execute();
      // Une demi-seconde de marge : le réseau peut rapprocher deux demandes bien espacées.
      return d.polledAt() != null && d.polledAt().isAfter(now.minusMillis(INTERVAL * 1000L - 500)) ? Outcome.refused("slow_down", "Demandez moins souvent.") : Outcome.refused("authorization_pending", "La personne n'a pas encore répondu.");
    }
    Grant grant = Grants.get(h, d.grantId());
    h.createUpdate("DELETE FROM devices WHERE hash = :hash").bind("hash", d.hash()).execute();
    return grant == null ? Outcome.gone("Accès retiré.") : Outcome.of(Grants.tokens(h, core, grant, client, grant.scopes(), true));
  }

  @GET @Path("userinfo")
  public Map<String, Object> userinfo(@HeaderParam("Authorization") String authorization) { return about(authorization); }

  @POST @Path("userinfo")
  public Map<String, Object> userinfoPost(@HeaderParam("Authorization") String authorization) { return about(authorization); }

  private Map<String, Object> about(String authorization) {
    String token = authorization != null && authorization.regionMatches(true, 0, "Bearer ", 0, 7) ? authorization.substring(7).strip() : "";
    return core.db().withHandle(h -> live(h, token)
      .filter(c -> List.of(c.path("scope").asText().split(" ")).contains("openid") && c.has("grant"))
      .flatMap(c -> Users.byId(h, UUID.fromString(c.path("sub").asText())).map(u -> Grants.about(u, List.of(c.path("scope").asText().split(" "))))))
      .orElseThrow(() -> new OAuth(401, "invalid_token", "Jeton absent, expiré ou retiré."));
  }

  /** Jeton d'accès encore valable, y compris au regard de ce qui a été retiré depuis. */
  private Optional<JsonNode> live(Handle h, String token) {
    return core.keys().read(token).filter(t -> t.type().equals("at+jwt")).map(t -> t.claims())
      .filter(c -> c.path("iss").asText().equals(core.address().toString()) && c.path("exp").asLong() > core.now().getEpochSecond())
      .filter(c -> !c.has("grant") || h.createQuery("SELECT EXISTS (SELECT 1 FROM grants g JOIN users u ON u.id = g.user_id AND NOT u.disabled WHERE g.id = :id)").bind("id", UUID.fromString(c.path("grant").asText())).mapTo(boolean.class).one());
  }

  @POST @Path("introspect") @Consumes(FORM)
  public Map<String, Object> introspect(@HeaderParam("Authorization") String authorization, MultivaluedMap<String, String> form) {
    Client client = client(authorization, form);
    if (client.secret() == null) throw new OAuth(401, "invalid_client", "Réservé aux applications qui ont un secret.");
    String token = required(form, "token");
    return core.db().withHandle(h -> {
      Map<String, Object> out = new LinkedHashMap<>();
      var access = live(h, token);
      if (access.isPresent()) {
        out.put("active", true);
        out.put("token_type", "Bearer");
        for (String name : List.of("iss", "sub", "aud", "client_id", "scope", "jti", "iat", "exp")) out.put(name, access.get().get(name));
        return out;
      }
      // Un jeton de renouvellement ne regarde que l'application qui le détient.
      var refresh = h.createQuery("SELECT g.id, g.user_id, g.client_id, g.session_id, g.scopes, g.methods, g.authenticated_at, g.nonce FROM refresh_tokens r JOIN grants g ON g.id = r.grant_id JOIN users u ON u.id = g.user_id AND NOT u.disabled WHERE r.hash = :hash AND r.used_at IS NULL AND r.expires_at > :now AND g.client_id = :client")
        .bind("hash", Crypto.hash(token)).bind("now", core.now()).bind("client", client.id()).mapTo(Grant.class).findOne();
      out.put("active", refresh.isPresent());
      refresh.ifPresent(g -> { out.put("sub", g.userId()); out.put("client_id", g.clientId()); out.put("scope", String.join(" ", g.scopes())); });
      return out;
    });
  }

  @POST @Path("revoke") @Consumes(FORM)
  public Response revoke(@HeaderParam("Authorization") String authorization, MultivaluedMap<String, String> form) {
    Client client = client(authorization, form);
    String token = required(form, "token");
    core.db().useTransaction(h -> {
      Optional<UUID> grant = core.keys().read(token).filter(t -> t.type().equals("at+jwt") && t.claims().has("grant")).map(t -> UUID.fromString(t.claims().path("grant").asText()))
        .or(() -> h.createQuery("SELECT grant_id FROM refresh_tokens WHERE hash = :hash").bind("hash", Crypto.hash(token)).mapTo(UUID.class).findOne());
      grant.ifPresent(id -> h.createUpdate("DELETE FROM grants WHERE id = :id AND client_id = :client").bind("id", id).bind("client", client.id()).execute());
    });
    // Un jeton inconnu reçoit la même réponse : le but, qu'il ne serve plus, est atteint.
    return Response.ok(Map.of()).build();
  }

  private Client client(String authorization, MultivaluedMap<String, String> form) {
    if (form.values().stream().anyMatch(v -> v.size() > 1)) throw new OAuth(400, "invalid_request", "Paramètre répété.");
    var presented = Clients.presented(authorization, form.getFirst("client_id"), form.getFirst("client_secret"));
    var client = presented == null ? Optional.<Client>empty() : core.db().withHandle(h -> Clients.find(h, presented.id()));
    return client.filter(c -> Clients.authentic(c, presented)).orElseThrow(() -> new OAuth(401, "invalid_client", "Application inconnue ou secret incorrect."));
  }

  private static String required(MultivaluedMap<String, String> form, String name) {
    String value = form.getFirst(name);
    if (value == null || value.isEmpty()) throw new OAuth(400, "invalid_request", name + " est obligatoire.");
    return value;
  }
}
