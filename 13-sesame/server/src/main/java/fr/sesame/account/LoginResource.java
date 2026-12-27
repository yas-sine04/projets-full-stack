package fr.sesame.account;

import fr.sesame.Core;
import fr.sesame.Events;
import fr.sesame.account.Sessions.Session;
import fr.sesame.account.Tickets.Purpose;
import fr.sesame.account.Users.User;
import fr.sesame.crypto.Crypto;
import fr.sesame.crypto.Passwords;
import fr.sesame.web.Caller;
import fr.sesame.web.Problem;
import fr.sesame.webauthn.WebAuthn;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.Response;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jdbi.v3.core.Handle;

@Path("/api")
public final class LoginResource {
  private final Core core;

  public LoginResource(Core core) { this.core = core; }

  record Me(UUID id, String name, String email, boolean admin, boolean second, boolean strong) {
    static Me of(Session s) { return new Me(s.userId(), s.name(), s.email(), s.admin(), s.second(), s.strong()); }
  }

  @GET @Path("session")
  public Map<String, Object> session(@Context HttpServletRequest r) {
    return Sessions.find(core, Caller.of(core, r)).<Map<String, Object>>map(s -> Map.of("me", Me.of(s))).orElse(Map.of());
  }

  @DELETE @Path("session")
  public Response logout(@Context HttpServletRequest r) {
    Caller from = Caller.of(core, r);
    Sessions.find(core, from).ifPresent(s -> core.db().useTransaction(h -> { Sessions.end(h, core.now(), List.of(s.id())); Events.add(h, core, Events.Kind.LOGOUT, s.userId(), null, null, from, null); }));
    return Response.noContent().header("Set-Cookie", Caller.cookie(core, null)).build();
  }

  record Credentials(String email, String password) {}

  @POST @Path("login")
  public Response login(@Context HttpServletRequest r, Credentials c) {
    if (c == null || c.email == null || c.password == null || c.password.length() > 1000) throw Problem.invalid("Indiquez votre adresse et votre mot de passe.");
    Caller from = Caller.of(core, r);
    String key = "mot de passe " + c.email.strip().toLowerCase(Locale.ROOT);
    // L'adresse IP d'un bureau est partagée : sa limite est plus large.
    Throttle.attempt(core, "adresse " + from.ip(), 100);
    Throttle.attempt(core, key.length() > 250 ? key.substring(0, 250) : key, 10);
    Optional<User> user = core.db().withHandle(h -> Users.byEmail(h, c.email));
    boolean good = Passwords.matches(c.password, user.map(User::password).orElse(null));
    if (!good || user.get().disabled()) {
      user.ifPresent(u -> core.db().useHandle(h -> Events.add(h, core, Events.Kind.LOGIN_FAILED, u.id(), null, null, from, "pwd")));
      throw new Problem(401, "WRONG", "Adresse ou mot de passe incorrect.");
    }
    Throttle.succeeded(core, key);
    Throttle.forgive(core, "adresse " + from.ip());
    return core.db().inTransaction(h -> {
      UUID id = user.get().id();
      if (Factors.totp(h, id, true).isPresent()) return Response.ok(Map.of("ticket", Tickets.create(h, core, Purpose.SECOND, id, Duration.ofMinutes(5)))).build();
      return opened(h, id, List.of("pwd"), from);
    });
  }

  record Second(String ticket, String code) {}

  @POST @Path("login/second")
  public Response second(@Context HttpServletRequest r, Second s) {
    if (s == null || s.code == null || s.code.length() > 40) throw Problem.invalid("Indiquez le code.");
    Caller from = Caller.of(core, r);
    var ticket = core.db().withHandle(h -> Tickets.look(h, core, Purpose.SECOND, s.ticket)).orElseThrow(() -> new Problem(410, "EXPIRED", "Cette connexion a expiré. Recommencez."));
    String key = "code " + ticket.userId();
    Throttle.attempt(core, key, 5);
    Response done = core.db().inTransaction(h -> {
      var user = Users.byId(h, ticket.userId()).filter(u -> !u.disabled());
      if (user.isEmpty()) return null;
      boolean totp = Factors.totp(h, ticket.userId(), true).filter(t -> Factors.accept(h, core, ticket.userId(), t, s.code)).isPresent();
      if (!totp && !Factors.useRecovery(h, ticket.userId(), s.code)) { Events.add(h, core, Events.Kind.LOGIN_FAILED, ticket.userId(), null, null, from, "otp"); return null; }
      if (Tickets.take(h, core, Purpose.SECOND, s.ticket).isEmpty()) return null;
      if (!totp) Events.add(h, core, Events.Kind.RECOVERY_USED, ticket.userId(), null, null, from, null);
      return opened(h, ticket.userId(), List.of("pwd", "otp", "mfa"), from);
    });
    if (done == null) throw new Problem(401, "WRONG", "Ce code n'est pas bon, ou a déjà servi.");
    Throttle.succeeded(core, key);
    return done;
  }

  /** Sans demander l'adresse : c'est l'appareil qui propose les comptes qu'il connaît. */
  @POST @Path("passkey/options")
  public Map<String, Object> passkeyOptions() {
    String challenge = core.db().withHandle(h -> Tickets.create(h, core, Purpose.PASSKEY_LOGIN, null, Duration.ofMinutes(5)));
    return Map.of("challenge", challenge, "rpId", core.webauthn().domain(), "userVerification", "required", "timeout", 300_000);
  }

  record Assertion(String challenge, String id, String clientData, String authenticatorData, String signature) {}

  @POST @Path("passkey/login")
  public Response passkey(@Context HttpServletRequest r, Assertion a) {
    Caller from = Caller.of(core, r);
    Problem wrong = new Problem(401, "WRONG", "Cette clé d'accès n'a pas été acceptée. Elle a peut-être été retirée du compte.");
    if (a == null || a.id == null || a.clientData == null || a.authenticatorData == null || a.signature == null) throw wrong;
    Response done = core.db().inTransaction(h -> {
      if (Tickets.take(h, core, Purpose.PASSKEY_LOGIN, a.challenge).isEmpty()) return null;
      try {
        var known = h.createQuery("SELECT p.* FROM passkeys p JOIN users u ON u.id = p.user_id AND NOT u.disabled WHERE credential = :id FOR UPDATE OF p").bind("id", Crypto.unbase64(a.id)).mapTo(Factors.Passkey.class).findOne();
        if (known.isEmpty()) return null;
        var k = known.get();
        try {
          var next = core.webauthn().authenticate(Crypto.unbase64(a.clientData), Crypto.unbase64(a.authenticatorData), Crypto.unbase64(a.signature), a.challenge, new WebAuthn.Credential(k.credential(), k.publicKey(), k.signCount(), k.synced()));
          h.createUpdate("UPDATE passkeys SET sign_count = :count, synced = :synced, used_at = :now WHERE id = :id").bind("count", next.signCount()).bind("synced", next.synced()).bind("now", core.now()).bind("id", k.id()).execute();
        } catch (WebAuthn.Rejected e) {
          Events.add(h, core, Events.Kind.LOGIN_FAILED, k.userId(), null, null, from, "clé : " + e.getMessage());
          return null;
        }
        return opened(h, k.userId(), List.of(k.synced() ? "swk" : "hwk", "user", "mfa"), from);
      } catch (IllegalArgumentException e) {
        return null; // base64 illisible
      }
    });
    if (done == null) throw wrong;
    return done;
  }

  private Response opened(Handle h, UUID user, List<String> methods, Caller from) {
    return Response.ok(Map.of("done", true)).header("Set-Cookie", Caller.cookie(core, Sessions.open(h, core, user, methods, from))).build();
  }

  // Invitation ou mot de passe oublié : un lien remis par l'administration.

  @GET @Path("links/{token}")
  public Map<String, Object> link(@PathParam("token") String token) {
    return core.db().withHandle(h -> {
      var user = Tickets.look(h, core, Purpose.LINK, token).flatMap(t -> Users.byId(h, t.userId())).filter(u -> !u.disabled()).orElseThrow(LoginResource::linkGone);
      return Map.of("name", user.name(), "email", user.email(), "first", user.password() == null);
    });
  }

  record NewPassword(String password) {}

  @POST @Path("links/{token}")
  public Response useLink(@Context HttpServletRequest r, @PathParam("token") String token, NewPassword n) {
    Caller from = Caller.of(core, r);
    var user = core.db().withHandle(h -> Tickets.look(h, core, Purpose.LINK, token).flatMap(t -> Users.byId(h, t.userId()))).orElseThrow(LoginResource::linkGone);
    String hash = checked(n == null ? null : n.password, user.email());
    return core.db().inTransaction(h -> {
      if (user.disabled() || Tickets.take(h, core, Purpose.LINK, token).isEmpty()) throw linkGone();
      h.createUpdate("UPDATE users SET password = :hash WHERE id = :id").bind("hash", hash).bind("id", user.id()).execute();
      Sessions.endEverything(h, core.now(), user.id());
      Events.add(h, core, Events.Kind.LINK_USED, user.id(), null, null, from, null);
      // Le lien remplace le mot de passe, pas le second moyen : il faudra toujours le présenter.
      if (Factors.totp(h, user.id(), true).isPresent()) return Response.ok(Map.of("ticket", Tickets.create(h, core, Purpose.SECOND, user.id(), Duration.ofMinutes(5)))).build();
      return opened(h, user.id(), List.of("pwd"), from);
    });
  }

  static String checked(String password, String email) {
    if (password == null) throw Problem.invalid("Choisissez un mot de passe.");
    String weakness = Passwords.weakness(password, email);
    if (weakness != null) throw Problem.invalid(weakness);
    return Passwords.hash(password);
  }

  private static Problem linkGone() { return new Problem(410, "EXPIRED", "Ce lien a déjà servi ou a expiré. Demandez-en un autre à l'administration."); }
}
