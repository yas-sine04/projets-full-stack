package fr.pouls.web;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.linecorp.armeria.common.HttpHeaderNames;
import com.linecorp.armeria.common.HttpRequest;
import com.linecorp.armeria.common.HttpResponse;
import com.linecorp.armeria.common.HttpStatus;
import com.linecorp.armeria.common.MediaType;
import com.linecorp.armeria.common.ResponseHeaders;
import com.linecorp.armeria.server.ServiceRequestContext;
import com.linecorp.armeria.server.annotation.Blocking;
import com.linecorp.armeria.server.annotation.Delete;
import com.linecorp.armeria.server.annotation.ExceptionHandler;
import com.linecorp.armeria.server.annotation.ExceptionHandlerFunction;
import com.linecorp.armeria.server.annotation.Get;
import com.linecorp.armeria.server.annotation.Param;
import com.linecorp.armeria.server.annotation.Post;
import com.linecorp.armeria.server.annotation.Put;
import fr.pouls.State.Dashboard;
import fr.pouls.State.Hook;
import fr.pouls.State.Rule;
import fr.pouls.State.Target;
import fr.pouls.State.Token;
import fr.pouls.StateFile;
import fr.pouls.alert.Alerts;
import fr.pouls.alert.Sender;
import fr.pouls.intake.Scraper;
import fr.pouls.query.Expr;
import fr.pouls.query.Parser;
import fr.pouls.query.QueryException;
import fr.pouls.store.Store;
import java.net.URI;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** L'API de la console : tableaux, règles, cibles, jetons. */
@Blocking
@ExceptionHandler(ConsoleApi.Errors.class)
public final class ConsoleApi {
  private static final Logger LOG = LoggerFactory.getLogger(ConsoleApi.class);

  private final StateFile file;
  private final Store store;
  private final Scraper scraper;
  private final Alerts alerts;
  private final Sender sender;
  private final Access access;
  private final Clock clock;
  private final int retentionDays;

  public ConsoleApi(StateFile file, Store store, Scraper scraper, Alerts alerts, Sender sender, Access access, Clock clock, int retentionDays) {
    this.file = file;
    this.store = store;
    this.scraper = scraper;
    this.alerts = alerts;
    this.sender = sender;
    this.access = access;
    this.clock = clock;
    this.retentionDays = retentionDays;
  }

  public static final class Errors implements ExceptionHandlerFunction {
    @Override public HttpResponse handleException(ServiceRequestContext ctx, HttpRequest request, Throwable cause) {
      while (cause instanceof java.util.concurrent.CompletionException && cause.getCause() != null) cause = cause.getCause();
      if (cause instanceof Problem p) return json(p.status, Map.of("code", p.code, "message", p.getMessage()));
      if (cause instanceof com.linecorp.armeria.common.ContentTooLargeException) return json(413, Map.of("code", "TOO_BIG", "message", "C'est trop gros."));
      LOG.error("{} {}", request.method(), request.path(), cause);
      return json(500, Map.of("code", "BROKEN", "message", "Le serveur a rencontré un problème."));
    }
  }

  static HttpResponse json(int status, Object body) {
    try {
      return HttpResponse.of(HttpStatus.valueOf(status), MediaType.JSON_UTF_8, StateFile.JSON.writeValueAsString(body));
    } catch (JsonProcessingException e) {
      throw new IllegalStateException(e);
    }
  }
  private static <T> T body(HttpRequest request, Class<T> type) {
    try {
      var value = StateFile.JSON.readValue(request.aggregate().join().contentUtf8(), type);
      if (value == null) throw Problem.invalid("Le corps est vide.");
      return value;
    } catch (JsonProcessingException e) {
      throw Problem.invalid("Le corps n'est pas du JSON attendu.");
    }
  }

  // Session

  @Get("/session")
  public HttpResponse session(HttpRequest request) { return json(200, Map.of("signedIn", access.signedIn(request))); }

  record Password(String password) {}
  @Post("/session")
  public HttpResponse signIn(ServiceRequestContext ctx, HttpRequest request) {
    if (request.contentType() == null || !request.contentType().is(MediaType.JSON)) throw new Problem(415, "JSON", "Le corps doit être du JSON.");
    return withCookie(access.signIn(ctx, request, body(request, Password.class).password()));
  }
  @Delete("/session")
  public HttpResponse signOut(HttpRequest request) { return withCookie(access.signOut(request)); }
  private static HttpResponse withCookie(com.linecorp.armeria.common.Cookie cookie) {
    return HttpResponse.of(ResponseHeaders.builder(HttpStatus.OK).contentType(MediaType.JSON_UTF_8).set(HttpHeaderNames.SET_COOKIE, cookie.toSetCookieHeader()).build(), com.linecorp.armeria.common.HttpData.ofUtf8("{}"));
  }

  // Vérifications communes

  private static String text(String value, int max, String what) {
    if (value == null || value.isBlank()) throw Problem.invalid(what + " : à remplir.");
    if (value.length() > max) throw Problem.invalid(what + " : " + max + " caractères au plus.");
    return value.strip();
  }
  private static String address(String value) {
    var url = text(value, 2000, "Adresse");
    try {
      var uri = URI.create(url);
      if (("http".equals(uri.getScheme()) || "https".equals(uri.getScheme())) && uri.getHost() != null && uri.getUserInfo() == null) return url;
    } catch (IllegalArgumentException e) { /* dit plus bas */ }
    throw Problem.invalid("L'adresse doit commencer par http:// ou https://, sans identifiants dedans.");
  }
  private static <T> List<T> add(List<T> list, T item, int max) {
    if (list.size() >= max) throw new Problem(409, "FULL", "Pas plus de " + max + ".");
    var out = new ArrayList<>(list);
    out.add(item);
    return List.copyOf(out);
  }
  private static <T> List<T> replace(List<T> list, Function<T, String> id, String wanted, T item) {
    if (list.stream().noneMatch(t -> id.apply(t).equals(wanted))) throw Problem.missing();
    return list.stream().map(t -> id.apply(t).equals(wanted) ? item : t).toList();
  }
  private static <T> List<T> remove(List<T> list, Function<T, String> id, String unwanted) { return list.stream().filter(t -> !id.apply(t).equals(unwanted)).toList(); }

  // Tableaux

  @Get("/dashboards")
  public HttpResponse dashboards(HttpRequest request) {
    access.requireConsole(request);
    return json(200, file.get().dashboards().stream().map(d -> Map.of("id", d.id(), "name", d.name(), "panels", d.panels().size())).toList());
  }
  @Get("/dashboards/{id}")
  public HttpResponse dashboard(HttpRequest request, @Param String id) {
    access.requireConsole(request);
    return json(200, file.get().dashboards().stream().filter(d -> d.id().equals(id)).findFirst().orElseThrow(Problem::missing));
  }
  @Post("/dashboards")
  public HttpResponse createDashboard(HttpRequest request) {
    access.requireConsole(request);
    var d = check(body(request, Dashboard.class), StateFile.random(9), 1);
    file.update(s -> s.withDashboards(add(s.dashboards(), d, 200)));
    return json(201, d);
  }
  @Put("/dashboards/{id}")
  public HttpResponse saveDashboard(HttpRequest request, @Param String id) {
    access.requireConsole(request);
    var given = body(request, Dashboard.class);
    var d = check(given, id, given.version() + 1);
    file.update(s -> {
      var current = s.dashboards().stream().filter(o -> o.id().equals(id)).findFirst().orElseThrow(Problem::missing);
      if (current.version() != given.version()) throw new Problem(409, "CHANGED", "Ce tableau a été modifié ailleurs entre-temps. Rechargez la page pour repartir de la dernière version.");
      return s.withDashboards(replace(s.dashboards(), Dashboard::id, id, d));
    });
    return json(200, d);
  }
  @Delete("/dashboards/{id}")
  public HttpResponse deleteDashboard(HttpRequest request, @Param String id) {
    access.requireConsole(request);
    file.update(s -> s.withDashboards(remove(s.dashboards(), Dashboard::id, id)));
    return json(200, Map.of());
  }

  private static Dashboard check(Dashboard d, String id, int version) {
    if (d.panels() == null || d.panels().size() > 60) throw Problem.invalid("Un tableau contient 60 graphiques au plus.");
    var panels = d.panels().stream().map(p -> {
      var title = text(p.title(), 120, "Titre du graphique");
      if (p.look() == null || p.width() < 1 || p.width() > 3) throw Problem.invalid(title + " : présentation inconnue.");
      if (p.queries() == null || p.queries().isEmpty() || p.queries().size() > 8) throw Problem.invalid(title + " : entre une et huit requêtes.");
      // Les requêtes peuvent contenir des variables ($machine) : elles sont vérifiées une fois remplies, à l'affichage.
      for (var q : p.queries()) { text(q.expr(), 5000, title + ", requête"); if (q.legend() != null && q.legend().length() > 200) throw Problem.invalid(title + " : légende trop longue."); }
      if (p.unit() != null && p.unit().length() > 20) throw Problem.invalid(title + " : unité trop longue.");
      return new fr.pouls.State.Panel(p.id() == null || p.id().isBlank() || p.id().length() > 40 ? StateFile.random(6) : p.id(), title, p.look(), p.queries(), p.unit() == null ? "" : p.unit(), p.width(), p.limit());
    }).toList();
    var variables = d.variables() == null ? List.<fr.pouls.State.Variable>of() : d.variables();
    if (variables.size() > 6) throw Problem.invalid("Six listes de choix au plus.");
    for (var v : variables) {
      if (v.name() == null || !v.name().matches("[a-z][a-z0-9_]{0,29}") || v.name().equals("interval")) throw Problem.invalid("Le nom d'une liste de choix s'écrit en minuscules, sans espace ni accent.");
      if (v.label() == null || !v.label().matches("[a-zA-Z_][a-zA-Z0-9_]{0,99}")) throw Problem.invalid("« " + v.label() + " » n'est pas un nom d'étiquette.");
    }
    return new Dashboard(id, text(d.name(), 80, "Nom"), version, variables, panels);
  }

  // Règles et alertes

  @Get("/alerts")
  public HttpResponse alerts(HttpRequest request) {
    access.requireConsole(request);
    var s = file.get();
    var rules = s.rules().stream().map(r -> {
      var m = new LinkedHashMap<String, Object>();
      m.put("rule", r);
      m.put("error", alerts.error(r.id()));
      m.put("alerts", s.alerts().stream().filter(a -> a.rule().equals(r.id())).toList());
      return m;
    }).toList();
    return json(200, Map.of("rules", rules, "incidents", s.incidents().stream().limit(200).toList(), "waiting", s.notices().size()));
  }
  @Post("/rules")
  public HttpResponse createRule(HttpRequest request) {
    access.requireConsole(request);
    var r = check(body(request, Rule.class), StateFile.random(9));
    file.update(s -> s.withRules(add(s.rules(), r, 500)));
    return json(201, r);
  }
  @Put("/rules/{id}")
  public HttpResponse saveRule(HttpRequest request, @Param String id) {
    access.requireConsole(request);
    var r = check(body(request, Rule.class), id);
    file.update(s -> s.withRules(replace(s.rules(), Rule::id, id, r)));
    return json(200, r);
  }
  @Delete("/rules/{id}")
  public HttpResponse deleteRule(HttpRequest request, @Param String id) {
    access.requireConsole(request);
    file.update(s -> s.withRules(remove(s.rules(), Rule::id, id)));
    return json(200, Map.of());
  }
  private static Rule check(Rule r, String id) {
    if (r.seconds() < 0 || r.seconds() > 7 * 86_400) throw Problem.invalid("La durée va de 0 à 7 jours.");
    if (r.severity() == null) throw Problem.invalid("La gravité est à choisir.");
    var query = text(r.query(), 5000, "Condition");
    try {
      if (Parser.parse(query).type() != Expr.Type.VECTOR) throw Problem.invalid("La condition doit rendre des séries, par exemple une comparaison.");
    } catch (QueryException e) {
      throw Problem.invalid(e.getMessage());
    }
    return new Rule(id, text(r.name(), 120, "Nom"), query, r.seconds(), r.severity(), r.message() == null ? "" : r.message().substring(0, Math.min(500, r.message().length())), Math.max(0, r.mutedUntil()));
  }

  // Destinataires

  @Get("/hooks")
  public HttpResponse hooks(HttpRequest request) {
    access.requireConsole(request);
    return json(200, file.get().hooks().stream().map(h -> {
      var m = new LinkedHashMap<String, Object>();
      m.put("id", h.id()); m.put("name", h.name()); m.put("url", h.url()); m.put("signed", h.secret() != null && !h.secret().isEmpty());
      m.put("last", sender.last(h.id()));
      m.put("waiting", file.get().notices().stream().filter(n -> n.hook().equals(h.id())).count());
      return m;
    }).toList());
  }
  @Post("/hooks")
  public HttpResponse createHook(HttpRequest request) {
    access.requireConsole(request);
    var h = body(request, Hook.class);
    var made = new Hook(StateFile.random(9), text(h.name(), 80, "Nom"), address(h.url()), h.secret() == null ? "" : h.secret().strip());
    file.update(s -> s.withHooks(add(s.hooks(), made, 50)));
    return json(201, Map.of("id", made.id()));
  }
  @Post("/hooks/{id}/test")
  public HttpResponse testHook(HttpRequest request, @Param String id) {
    access.requireConsole(request);
    var hook = file.get().hooks().stream().filter(h -> h.id().equals(id)).findFirst().orElseThrow(Problem::missing);
    var error = sender.post(hook, StateFile.JSON.createObjectNode().put("id", StateFile.random(12)).put("status", "test").put("text", "Essai envoyé depuis Pouls. Les alertes arriveront ici.").toString());
    if (error != null) throw new Problem(502, "NOT_SENT", "Le message n'est pas arrivé : " + error + ".");
    return json(200, Map.of());
  }
  @Delete("/hooks/{id}")
  public HttpResponse deleteHook(HttpRequest request, @Param String id) {
    access.requireConsole(request);
    file.update(s -> s.withHooks(remove(s.hooks(), Hook::id, id)));
    return json(200, Map.of());
  }

  // Sources

  @Get("/targets")
  public HttpResponse targets(HttpRequest request) {
    access.requireConsole(request);
    return json(200, file.get().targets().stream().map(t -> {
      var m = new LinkedHashMap<String, Object>();
      m.put("id", t.id()); m.put("job", t.job()); m.put("url", t.url()); m.put("seconds", t.seconds()); m.put("labels", t.labels());
      m.put("bearer", t.bearer() != null && !t.bearer().isEmpty());
      m.put("status", scraper.status(t.id()));
      return m;
    }).toList());
  }
  @Post("/targets")
  public HttpResponse createTarget(HttpRequest request) {
    access.requireConsole(request);
    var t = body(request, Target.class);
    if (t.seconds() < 5 || t.seconds() > 240) throw Problem.invalid("Un relevé toutes les 5 à 240 secondes : au-delà de cinq minutes, une série passe pour arrêtée.");
    var labels = t.labels() == null ? Map.<String, String>of() : t.labels();
    if (labels.size() > 20) throw Problem.invalid("Vingt étiquettes au plus.");
    labels.forEach((k, v) -> { if (!k.matches("[a-zA-Z_][a-zA-Z0-9_]*") || k.startsWith("__") || k.equals("job") || v == null || v.length() > 200) throw Problem.invalid("« " + k + " » n'est pas une étiquette possible."); });
    var made = new Target(StateFile.random(9), text(t.job(), 80, "Nom"), address(t.url()), t.seconds(), Map.copyOf(labels), t.bearer() == null ? "" : t.bearer().strip());
    file.update(s -> {
      if (s.targets().stream().anyMatch(o -> o.url().equals(made.url()) && o.job().equals(made.job()))) throw new Problem(409, "EXISTS", "Cette adresse est déjà relevée sous ce nom.");
      return s.withTargets(add(s.targets(), made, 1000));
    });
    return json(201, Map.of("id", made.id()));
  }
  @Delete("/targets/{id}")
  public HttpResponse deleteTarget(HttpRequest request, @Param String id) {
    access.requireConsole(request);
    file.update(s -> s.withTargets(remove(s.targets(), Target::id, id)));
    return json(200, Map.of());
  }

  // Jetons et stockage

  @Get("/tokens")
  public HttpResponse tokens(HttpRequest request) {
    access.requireConsole(request);
    return json(200, file.get().tokens().stream().map(t -> Map.of("id", t.id(), "name", t.name(), "write", t.write(), "createdAt", t.createdAt())).toList());
  }
  @Post("/tokens")
  public HttpResponse createToken(HttpRequest request) {
    access.requireConsole(request);
    var t = body(request, Token.class);
    var secret = "pouls_" + StateFile.random(32);
    var made = new Token(StateFile.random(9), text(t.name(), 80, "Nom"), t.write(), Access.hash(secret), clock.millis());
    file.update(s -> s.withTokens(add(s.tokens(), made, 200)));
    return json(201, Map.of("id", made.id(), "token", secret));
  }
  @Delete("/tokens/{id}")
  public HttpResponse deleteToken(HttpRequest request, @Param String id) {
    access.requireConsole(request);
    file.update(s -> s.withTokens(remove(s.tokens(), Token::id, id)));
    return json(200, Map.of());
  }
  @Get("/storage")
  public HttpResponse storage(HttpRequest request) {
    access.requireConsole(request);
    return json(200, Map.of("stats", store.stats(), "retentionDays", retentionDays));
  }
}
