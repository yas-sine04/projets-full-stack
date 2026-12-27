package fr.sesame.account;

import fr.sesame.Core;
import fr.sesame.Events;
import fr.sesame.Events.Kind;
import fr.sesame.account.Sessions.Session;
import fr.sesame.account.Tickets.Purpose;
import fr.sesame.crypto.Crypto;
import fr.sesame.crypto.Passwords;
import fr.sesame.web.Caller;
import fr.sesame.web.Problem;
import fr.sesame.webauthn.WebAuthn;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.Response;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jdbi.v3.core.Handle;

/** Ce que chacun fait de son propre compte. */
@Path("/api/account")
public final class AccountResource {
  private final Core core;

  public AccountResource(Core core) { this.core = core; }

  @GET
  public Map<String, Object> account(@Context HttpServletRequest r) {
    Session s = Sessions.required(core, Caller.of(core, r));
    return core.db().withHandle(h -> {
      var user = Users.byId(h, s.userId()).orElseThrow();
      Map<String, Object> out = new LinkedHashMap<>();
      out.put("name", user.name());
      out.put("email", user.email());
      out.put("groups", user.groups());
      out.put("password", user.password() != null);
      out.put("totp", h.createQuery("SELECT EXISTS (SELECT 1 FROM totp WHERE user_id = :user AND confirmed)").bind("user", s.userId()).mapTo(boolean.class).one());
      out.put("recoveryCodes", h.createQuery("SELECT count(*) FROM recovery_codes WHERE user_id = :user").bind("user", s.userId()).mapTo(int.class).one());
      out.put("passkeys", Factors.passkeys(h, s.userId()).stream().map(p -> { var m = new LinkedHashMap<String, Object>(); m.put("id", p.id()); m.put("name", p.name()); m.put("synced", p.synced()); m.put("createdAt", p.createdAt().toEpochMilli()); m.put("usedAt", p.usedAt() == null ? null : p.usedAt().toEpochMilli()); return m; }).toList());
      out.put("sessions", Sessions.of(h, core, s.userId()).stream().map(x -> Map.of("id", x.id(), "current", x.id().equals(s.id()), "agent", x.agent(), "ip", x.ip(), "createdAt", x.createdAt().toEpochMilli(), "seenAt", x.seenAt().toEpochMilli())).toList());
      return out;
    });
  }

  record Name(String name) {}

  @PUT @Path("name")
  public void rename(@Context HttpServletRequest r, Name n) {
    Session s = Sessions.required(core, Caller.of(core, r));
    core.db().useHandle(h -> h.createUpdate("UPDATE users SET name = :name WHERE id = :id").bind("name", Users.name(n == null ? null : n.name)).bind("id", s.userId()).execute());
  }

  record NewPassword(String password) {}

  @PUT @Path("password")
  public void password(@Context HttpServletRequest r, NewPassword n) {
    Caller from = Caller.of(core, r);
    Session s = Sessions.sensitive(core, from);
    String hash = LoginResource.checked(n == null ? null : n.password, s.email());
    core.db().useTransaction(h -> {
      h.createUpdate("UPDATE users SET password = :hash WHERE id = :id").bind("hash", hash).bind("id", s.userId()).execute();
      // Si l'ancien mot de passe avait fuité, ceux qui s'en servaient sortent.
      Sessions.end(h, core.now(), Sessions.ids(h, s.userId()).stream().filter(id -> !id.equals(s.id())).toList());
      Events.add(h, core, Kind.PASSWORD_CHANGED, s.userId(), null, null, from, null);
    });
  }

  @POST @Path("passkeys/options")
  public Map<String, Object> passkeyOptions(@Context HttpServletRequest r) {
    Session s = Sessions.sensitive(core, Caller.of(core, r));
    return core.db().withHandle(h -> Map.of(
      "challenge", Tickets.create(h, core, Purpose.PASSKEY_ADD, s.userId(), Duration.ofMinutes(5)),
      "rp", Map.of("id", core.webauthn().domain(), "name", "Sésame"),
      "user", Map.of("id", Crypto.base64(ByteBuffer.allocate(16).putLong(s.userId().getMostSignificantBits()).putLong(s.userId().getLeastSignificantBits()).array()), "name", s.email(), "displayName", s.name()),
      "pubKeyCredParams", WebAuthn.ALGORITHMS.stream().map(a -> Map.of("type", "public-key", "alg", a)).toList(),
      "excludeCredentials", Factors.passkeys(h, s.userId()).stream().map(p -> Map.of("type", "public-key", "id", Crypto.base64(p.credential()))).toList(),
      "authenticatorSelection", Map.of("residentKey", "required", "requireResidentKey", true, "userVerification", "required"),
      "attestation", "none", "timeout", 300_000));
  }

  record Added(String challenge, String clientData, String attestation, String name) {}

  @POST @Path("passkeys")
  public void addPasskey(@Context HttpServletRequest r, Added a) {
    Caller from = Caller.of(core, r);
    Session s = Sessions.sensitive(core, from);
    if (a == null || a.clientData == null || a.attestation == null) throw Problem.invalid("Réponse de l'appareil incomplète.");
    String name = Users.name(a.name);
    core.db().useTransaction(h -> {
      if (Tickets.take(h, core, Purpose.PASSKEY_ADD, a.challenge).filter(t -> t.userId().equals(s.userId())).isEmpty()) throw new Problem(410, "EXPIRED", "L'ajout a pris trop de temps. Recommencez.");
      if (Factors.passkeys(h, s.userId()).size() >= 20) throw Problem.invalid("Vingt clés au plus par compte.");
      try {
        var c = core.webauthn().register(Crypto.unbase64(a.clientData), Crypto.unbase64(a.attestation), a.challenge);
        int added = h.createUpdate("INSERT INTO passkeys (id, user_id, credential, public_key, sign_count, synced, name, created_at) VALUES (gen_random_uuid(), :user, :credential, :key, :count, :synced, :name, :now) ON CONFLICT (credential) DO NOTHING")
          .bind("user", s.userId()).bind("credential", c.id()).bind("key", c.publicKey()).bind("count", c.signCount()).bind("synced", c.synced()).bind("name", name).bind("now", core.now()).execute();
        if (added == 0) throw new Problem(409, "EXISTS", "Cette clé est déjà enregistrée.");
      } catch (WebAuthn.Rejected | IllegalArgumentException e) {
        throw Problem.invalid("Cette clé n'a pas pu être vérifiée.");
      }
      becomeStrong(h, s);
      Events.add(h, core, Kind.PASSKEY_ADDED, s.userId(), null, null, from, name);
    });
  }

  /** La personne vient de présenter un second moyen dans une session fraîche : la session le retient, sinon elle devrait se reconnecter aussitôt. */
  private static void becomeStrong(Handle h, Session s) {
    if (!s.strong()) h.createUpdate("UPDATE sessions SET methods = methods || ARRAY['mfa'] WHERE id = :id").bind("id", s.id()).execute();
  }

  @DELETE @Path("passkeys/{id}")
  public void removePasskey(@Context HttpServletRequest r, @PathParam("id") UUID id) {
    Caller from = Caller.of(core, r);
    Session s = Sessions.sensitive(core, from);
    core.db().useTransaction(h -> {
      var user = Users.byId(h, s.userId()).orElseThrow();
      var keys = Factors.passkeys(h, s.userId());
      var key = keys.stream().filter(k -> k.id().equals(id)).findFirst().orElseThrow(() -> Problem.missing("Cette clé n'existe plus."));
      if (keys.size() == 1 && user.password() == null) throw Problem.invalid("C'est votre seul moyen de connexion. Choisissez d'abord un mot de passe ou ajoutez une autre clé.");
      h.createUpdate("DELETE FROM passkeys WHERE id = :id").bind("id", id).execute();
      Events.add(h, core, Kind.PASSKEY_REMOVED, s.userId(), null, null, from, key.name());
    });
  }

  @POST @Path("totp")
  public Map<String, Object> prepareTotp(@Context HttpServletRequest r) {
    Session s = Sessions.sensitive(core, Caller.of(core, r));
    byte[] secret = Crypto.random(20);
    int saved = core.db().withHandle(h -> h.createUpdate("INSERT INTO totp (user_id, secret) VALUES (:user, :secret) ON CONFLICT (user_id) DO UPDATE SET secret = :secret, last_step = 0 WHERE NOT totp.confirmed").bind("user", s.userId()).bind("secret", core.vault().seal(secret, "totp " + s.userId())).execute());
    if (saved == 0) throw new Problem(409, "EXISTS", "Une application de codes est déjà en place. Retirez-la d'abord.");
    String text = fr.sesame.crypto.Totp.base32(secret);
    var label = java.net.URLEncoder.encode("Sésame:" + s.email(), java.nio.charset.StandardCharsets.UTF_8).replace("+", "%20").replace("%3A", ":");
    return Map.of("secret", text, "address", "otpauth://totp/" + label + "?secret=" + text + "&issuer=S%C3%A9same");
  }

  record Code(String code) {}

  @POST @Path("totp/confirm")
  public Map<String, Object> confirmTotp(@Context HttpServletRequest r, Code c) {
    Caller from = Caller.of(core, r);
    Session s = Sessions.sensitive(core, from);
    if (c == null || c.code == null) throw Problem.invalid("Indiquez le code.");
    Throttle.attempt(core, "code " + s.userId(), 10);
    return core.db().inTransaction(h -> {
      var totp = Factors.totp(h, s.userId(), false).orElseThrow(() -> Problem.missing("Recommencez l'ajout."));
      if (!Factors.accept(h, core, s.userId(), totp, c.code)) throw Problem.invalid("Ce code n'est pas bon. Vérifiez l'heure de votre téléphone.");
      becomeStrong(h, s);
      Events.add(h, core, Kind.TOTP_ON, s.userId(), null, null, from, null);
      return Map.of("codes", Factors.renewRecovery(h, s.userId()));
    });
  }

  @DELETE @Path("totp")
  public void removeTotp(@Context HttpServletRequest r) {
    Caller from = Caller.of(core, r);
    Session s = Sessions.sensitive(core, from);
    core.db().useTransaction(h -> { Factors.removeTotp(h, s.userId()); Events.add(h, core, Kind.TOTP_OFF, s.userId(), null, null, from, null); });
  }

  @POST @Path("recovery-codes")
  public Map<String, Object> recoveryCodes(@Context HttpServletRequest r) {
    Caller from = Caller.of(core, r);
    Session s = Sessions.sensitive(core, from);
    return core.db().inTransaction(h -> {
      if (Factors.totp(h, s.userId(), true).isEmpty()) throw Problem.invalid("Les codes de secours accompagnent une application de codes.");
      Events.add(h, core, Kind.RECOVERY_RENEWED, s.userId(), null, null, from, null);
      return Map.of("codes", Factors.renewRecovery(h, s.userId()));
    });
  }

  @DELETE @Path("sessions/{id}")
  public void endSession(@Context HttpServletRequest r, @PathParam("id") UUID id) {
    Caller from = Caller.of(core, r);
    Session s = Sessions.required(core, from);
    core.db().useTransaction(h -> {
      if (!Sessions.ids(h, s.userId()).contains(id)) throw Problem.missing("Cette session est déjà terminée.");
      Sessions.end(h, core.now(), List.of(id));
      Events.add(h, core, Kind.SESSION_ENDED, s.userId(), null, null, from, null);
    });
  }

  @GET @Path("applications")
  public List<Map<String, Object>> applications(@Context HttpServletRequest r) {
    Session s = Sessions.required(core, Caller.of(core, r));
    return core.db().withHandle(h -> h.createQuery("""
      SELECT c.id, c.name, max(g.used_at) AS used, array_remove(array_agg(DISTINCT x.scope), NULL) AS scopes, coalesce(bool_or('offline_access' = ANY(g.scopes)), false) AS offline
      FROM clients c LEFT JOIN grants g ON g.client_id = c.id AND g.user_id = :user LEFT JOIN consents o ON o.client_id = c.id AND o.user_id = :user LEFT JOIN LATERAL unnest(g.scopes || o.scopes) AS x(scope) ON true
      WHERE g.id IS NOT NULL OR o.client_id IS NOT NULL GROUP BY c.id ORDER BY lower(c.name)""").bind("user", s.userId()).map((row, c) -> {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", row.getString("id"));
        m.put("name", row.getString("name"));
        m.put("usedAt", row.getTimestamp("used") == null ? null : row.getTimestamp("used").getTime());
        m.put("scopes", row.getArray("scopes").getArray());
        m.put("offline", row.getBoolean("offline"));
        return m;
      }).list());
  }

  @DELETE @Path("applications/{id}")
  public void removeApplication(@Context HttpServletRequest r, @PathParam("id") String id) {
    Caller from = Caller.of(core, r);
    Session s = Sessions.required(core, from);
    core.db().useTransaction(h -> {
      h.createUpdate("DELETE FROM grants WHERE user_id = :user AND client_id = :client").bind("user", s.userId()).bind("client", id).execute();
      h.createUpdate("DELETE FROM consents WHERE user_id = :user AND client_id = :client").bind("user", s.userId()).bind("client", id).execute();
      Events.add(h, core, Kind.APP_REVOKED, s.userId(), null, id, from, null);
    });
  }

  @GET @Path("events")
  public List<Map<String, Object>> events(@Context HttpServletRequest r) {
    Session s = Sessions.required(core, Caller.of(core, r));
    return core.db().withHandle(h -> events(h, "e.user_id = :user", s.userId(), Long.MAX_VALUE, 50));
  }

  static List<Map<String, Object>> events(Handle h, String where, UUID user, long before, int limit) {
    return h.createQuery("SELECT e.id, e.at, e.kind, e.ip, e.agent, e.detail, u.name AS person, a.name AS actor, coalesce(c.name, e.client_id) AS client FROM events e LEFT JOIN users u ON u.id = e.user_id LEFT JOIN users a ON a.id = e.actor_id LEFT JOIN clients c ON c.id = e.client_id WHERE " + where + " AND e.id < :before AND (CAST(:user AS uuid) IS NULL OR e.user_id = :user) ORDER BY e.id DESC LIMIT :limit")
      .bind("user", user).bind("before", before).bind("limit", limit).map((row, c) -> {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", row.getLong("id"));
        m.put("at", row.getTimestamp("at").getTime());
        for (String name : List.of("kind", "ip", "agent", "detail", "person", "actor", "client")) m.put(name, row.getString(name));
        return m;
      }).list();
  }
}
