package fr.sesame.oidc;

import fr.sesame.Core;
import fr.sesame.Events;
import fr.sesame.account.Sessions;
import fr.sesame.account.Sessions.Session;
import fr.sesame.oidc.Clients.Client;
import fr.sesame.oidc.Requests.Kind;
import fr.sesame.oidc.Requests.Request;
import fr.sesame.web.Caller;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.UriInfo;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/** Entrée et sortie : la personne arrive depuis une application, avec son navigateur. */
@Path("/oauth")
public final class AuthorizeResource {
  private static final Pattern CHALLENGE = Pattern.compile("[A-Za-z0-9_-]{43}");
  private static final List<String> PROMPTS = List.of("none", "login", "consent", "select_account");
  private final Core core;

  public AuthorizeResource(Core core) { this.core = core; }

  @GET @Path("authorize")
  public Response authorize(@Context UriInfo uri, @Context HttpServletRequest r) { return authorize(uri.getQueryParameters(), Caller.of(core, r)); }

  @POST @Path("authorize") @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
  public Response authorizeForm(MultivaluedMap<String, String> form, @Context HttpServletRequest r) { return authorize(form, Caller.of(core, r)); }

  private Response authorize(MultivaluedMap<String, String> in, Caller from) {
    boolean repeated = in.values().stream().anyMatch(v -> v.size() > 1);
    Client client = core.db().withHandle(h -> Clients.find(h, in.getFirst("client_id"))).orElse(null);
    String redirect = in.getFirst("redirect_uri");
    // Tant que l'adresse de retour n'est pas reconnue, on n'y envoie personne, même pour annoncer une erreur.
    if (repeated || client == null) return go(Requests.page(core, "/erreur", Map.of("raison", "application")));
    if (!Clients.accepts(client.redirectUris(), redirect)) return go(Requests.page(core, "/erreur", Map.of("raison", "retour", "application", client.name())));

    String prompt = in.getFirst("prompt"), maxAge = in.getFirst("max_age"), challenge = in.getFirst("code_challenge");
    List<String> prompts = prompt == null || prompt.isBlank() ? List.of() : List.of(prompt.strip().split(" +"));
    Long age = maxAge != null && maxAge.matches("\\d{1,9}") ? Long.valueOf(maxAge) : null;
    Request request = new Request(null, client.id(), Kind.LOGIN, redirect, Scopes.parse(in.getFirst("scope")), in.getFirst("state"), in.getFirst("nonce"), challenge, prompts, age, in.getFirst("login_hint"), core.now());
    String[] refusal = refusal(in, client, request, maxAge);
    if (refusal != null) return go(URI.create(Requests.refuse(core, request, refusal[0], refusal[1])));

    Optional<Session> session = Sessions.find(core, from);
    return go(core.db().inTransaction(h -> {
      Session s = session.orElse(null);
      Decision d = Decision.of(request, client, s, s != null && Clients.open(h, client, s.userId()), s == null ? List.of() : Requests.consented(h, s, client), false);
      if (prompts.contains("none")) {
        String hint = in.getFirst("id_token_hint");
        if (d != Decision.LOGIN && hint != null && core.keys().read(hint).filter(t -> t.claims().path("sub").asText().equals(s.userId().toString())).isEmpty()) d = Decision.LOGIN;
        String error = switch (d) { case LOGIN -> "login_required"; case CONSENT -> "consent_required"; case FORBIDDEN -> "access_denied"; case STRONGER, ENROLL -> "interaction_required"; case DONE -> null; };
        if (error != null) return URI.create(Requests.refuse(core, request, error, "Une intervention de la personne est nécessaire."));
      }
      if (d == Decision.DONE) return URI.create(Requests.complete(h, core, request, s));
      return Requests.page(core, "/connexion", Map.of("demande", Requests.save(h, core, request)));
    }));
  }

  private static String[] refusal(MultivaluedMap<String, String> in, Client client, Request r, String maxAge) {
    if (in.getFirst("request") != null) return new String[] {"request_not_supported", "Le paramètre request n'est pas pris en charge."};
    if (in.getFirst("request_uri") != null) return new String[] {"request_uri_not_supported", "Le paramètre request_uri n'est pas pris en charge."};
    if (!"code".equals(in.getFirst("response_type"))) return new String[] {in.getFirst("response_type") == null ? "invalid_request" : "unsupported_response_type", "Seul response_type=code est accepté."};
    if (in.getFirst("response_mode") != null && !"query".equals(in.getFirst("response_mode"))) return new String[] {"invalid_request", "Seul response_mode=query est accepté."};
    if (r.scopes().isEmpty()) return new String[] {"invalid_scope", "Aucun droit connu n'est demandé."};
    if (!PROMPTS.containsAll(r.prompt()) || r.prompt().contains("none") && r.prompt().size() > 1) return new String[] {"invalid_request", "prompt invalide."};
    if (maxAge != null && r.maxAge() == null) return new String[] {"invalid_request", "max_age invalide."};
    if (r.challenge() == null && client.secret() == null) return new String[] {"invalid_request", "Une application sans secret doit utiliser PKCE (code_challenge)."};
    // « plain » n'est pas accepté : il ne protège pas d'une adresse lue au passage.
    if (r.challenge() != null && (!"S256".equals(in.getFirst("code_challenge_method")) || !CHALLENGE.matcher(r.challenge()).matches())) return new String[] {"invalid_request", "code_challenge doit utiliser S256."};
    if (length(r.state()) > 2000 || length(r.nonce()) > 2000 || length(r.loginHint()) > 200) return new String[] {"invalid_request", "Paramètre trop long."};
    return null;
  }

  private static int length(String s) { return s == null ? 0 : s.length(); }

  @GET @Path("logout")
  public Response logout(@Context UriInfo uri, @Context HttpServletRequest r) { return logout(uri.getQueryParameters(), Caller.of(core, r)); }

  @POST @Path("logout") @Consumes(MediaType.APPLICATION_FORM_URLENCODED)
  public Response logoutForm(MultivaluedMap<String, String> form, @Context HttpServletRequest r) { return logout(form, Caller.of(core, r)); }

  private Response logout(MultivaluedMap<String, String> in, Caller from) {
    var hint = Optional.ofNullable(in.getFirst("id_token_hint")).flatMap(core.keys()::read).filter(t -> t.type().equals("JWT")).map(t -> t.claims());
    String id = hint.map(c -> c.path("aud").asText()).orElse(in.getFirst("client_id")), back = in.getFirst("post_logout_redirect_uri");
    boolean clash = hint.isPresent() && in.getFirst("client_id") != null && !in.getFirst("client_id").equals(id);
    var client = core.db().withHandle(h -> Clients.find(h, id));
    boolean known = !clash && back != null && client.isPresent() && Clients.accepts(client.get().logoutUris(), back);
    Request request = new Request(null, client.map(Client::id).orElse(null), Kind.LOGOUT, known ? back : core.address() + "/deconnecte", List.of(), known ? in.getFirst("state") : null, null, null, List.of(), null, null, core.now());
    Optional<Session> session = Sessions.find(core, from);
    if (session.isEmpty()) return go(URI.create(Requests.with(request.redirectUri(), state(request))));
    // Un jeton de cette session prouve que l'application y était : inutile de redemander. Sinon, un site quelconque pourrait déconnecter les gens.
    if (hint.filter(c -> c.path("sid").asText().equals(session.get().id().toString())).isPresent() && !clash) return leave(core, session.get(), request, from);
    return go(Requests.page(core, "/deconnexion", Map.of("demande", core.db().inTransaction(h -> Requests.save(h, core, request)))));
  }

  private static Map<String, String> state(Request r) { return r.state() == null ? Map.of() : Map.of("state", r.state()); }

  static String leaveTo(Core core, Session s, Request request, Caller from) {
    core.db().useTransaction(h -> { Sessions.end(h, core.now(), List.of(s.id())); Events.add(h, core, Events.Kind.LOGOUT, s.userId(), null, request.clientId(), from, null); });
    return Requests.with(request.redirectUri(), state(request));
  }

  private static Response leave(Core core, Session s, Request request, Caller from) {
    return Response.seeOther(URI.create(leaveTo(core, s, request, from))).header("Set-Cookie", Caller.cookie(core, null)).build();
  }

  private static Response go(URI to) { return Response.seeOther(to).build(); }
}
