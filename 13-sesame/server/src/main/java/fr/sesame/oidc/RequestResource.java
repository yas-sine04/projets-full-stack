package fr.sesame.oidc;

import fr.sesame.Core;
import fr.sesame.account.Sessions;
import fr.sesame.account.Sessions.Session;
import fr.sesame.account.Throttle;
import fr.sesame.oidc.Clients.Client;
import fr.sesame.oidc.Grants.Device;
import fr.sesame.oidc.Requests.Kind;
import fr.sesame.oidc.Requests.Request;
import fr.sesame.web.Caller;
import fr.sesame.web.Problem;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.Response;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jdbi.v3.core.Handle;

/** Dialogue entre la page de connexion et une demande en cours. */
@Path("/api")
public final class RequestResource {
  private final Core core;

  public RequestResource(Core core) { this.core = core; }

  /** allow : accord (true), refus (false), ou simple question sur l'étape suivante (null). user : le compte affiché au moment de l'accord. */
  record Answer(Boolean allow, UUID user) {}

  @POST @Path("requests/{token}")
  public Map<String, Object> next(@Context HttpServletRequest http, @PathParam("token") String token, Answer answer) {
    Caller from = Caller.of(core, http);
    Session s = Sessions.find(core, from).orElse(null);
    Boolean allow = answer == null ? null : answer.allow;
    return core.db().inTransaction(h -> {
      Request r = Requests.find(h, core, Kind.LOGIN, token).orElseThrow(() -> new Problem(410, "EXPIRED", "Cette demande de connexion a expiré. Retournez à l'application et recommencez."));
      Client client = Clients.find(h, r.clientId()).orElseThrow();
      if (Boolean.FALSE.equals(allow)) { Requests.forget(h, r); return Map.of("redirect", Requests.refuse(core, r, "access_denied", "La personne a refusé.")); }
      boolean open = s != null && Clients.open(h, client, s.userId());
      List<String> before = s == null ? List.of() : Requests.consented(h, s, client);
      Decision d = Decision.of(r, client, s, open, before, false);
      // L'accord ne vaut que pour la question posée, et pour le compte qui l'a vue.
      if (d == Decision.CONSENT && Boolean.TRUE.equals(allow) && s.userId().equals(answer.user)) { Requests.consent(h, core, s, client, r.scopes(), from); d = Decision.DONE; }
      if (d == Decision.DONE) { Requests.forget(h, r); return Map.of("redirect", Requests.complete(h, core, r, s)); }
      Map<String, Object> out = new LinkedHashMap<>();
      out.put("step", d);
      out.put("application", client.name());
      out.put("scopes", r.scopes());
      out.put("already", before);
      out.put("site", site(r.redirectUri()));
      if (r.loginHint() != null) out.put("hint", r.loginHint());
      if (s != null) out.put("user", Map.of("id", s.userId(), "name", s.name(), "email", s.email()));
      return out;
    });
  }

  /** Le nom d'une application est choisi par elle ; l'adresse où l'on repart, non. */
  private static String site(String address) {
    var u = java.net.URI.create(address);
    return u.getHost() == null ? u.getScheme() : u.getHost();
  }

  @POST @Path("logout/{token}")
  public Response logout(@Context HttpServletRequest http, @PathParam("token") String token) {
    Caller from = Caller.of(core, http);
    Request r = core.db().inTransaction(h -> { Optional<Request> found = Requests.find(h, core, Kind.LOGOUT, token); found.ifPresent(x -> Requests.forget(h, x)); return found; }).orElseThrow(() -> new Problem(410, "EXPIRED", "Cette demande a expiré."));
    String to = Sessions.find(core, from).map(s -> AuthorizeResource.leaveTo(core, s, r, from)).orElse(r.redirectUri());
    return Response.ok(Map.of("redirect", to)).header("Set-Cookie", Caller.cookie(core, null)).build();
  }

  @POST @Path("devices/{code}")
  public Map<String, Object> device(@Context HttpServletRequest http, @PathParam("code") String code, Answer answer) {
    Caller from = Caller.of(core, http);
    Session s = Sessions.find(core, from).orElseThrow(() -> new Problem(401, "SIGNED_OUT", "Connectez-vous pour continuer."));
    String key = "appareil " + s.userId();
    // Le code est court : sans frein, on finirait par tomber sur celui de quelqu'un d'autre.
    Throttle.attempt(core, key, 20);
    return core.db().inTransaction(h -> {
      Device d = pending(h, code).orElseThrow(() -> Problem.missing("Ce code n'existe pas ou a expiré. Vérifiez-le sur l'appareil."));
      Client client = Clients.find(h, d.clientId()).orElseThrow();
      if (!Clients.open(h, client, s.userId())) throw new Problem(403, "FORBIDDEN", "Votre compte n'a pas accès à " + client.name() + ".");
      if (client.strong() && !s.strong()) throw new Problem(403, "STRONGER", client.name() + " demande une double vérification. Reconnectez-vous avec une clé d'accès ou un code.");
      if (answer == null || answer.allow == null) return Map.of("application", client.name(), "scopes", d.scopes(), "code", d.userCode());
      UUID grant = answer.allow ? Grants.create(h, core, s, client.id(), d.scopes(), null) : null;
      if (answer.allow) Requests.consent(h, core, s, client, d.scopes(), from);
      h.createUpdate("UPDATE devices SET state = :state, grant_id = :grant WHERE hash = :hash").bind("state", answer.allow ? "ALLOWED" : "DENIED").bind("grant", grant).bind("hash", d.hash()).execute();
      return Map.of("done", true);
    });
  }

  private Optional<Device> pending(Handle h, String code) {
    String c = code.toUpperCase(Locale.ROOT).replaceAll("[^A-Z]", "");
    if (c.length() != 8) return Optional.empty();
    return h.createQuery("SELECT * FROM devices WHERE user_code = :code AND state = 'PENDING' AND expires_at > :now FOR UPDATE").bind("code", c.substring(0, 4) + "-" + c.substring(4)).bind("now", core.now()).mapTo(Device.class).findOne();
  }
}
