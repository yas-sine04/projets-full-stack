package fr.quai.web;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import fr.quai.core.ApiException;
import fr.quai.gtfs.GtfsException;
import fr.quai.live.Network;
import fr.quai.plan.Planner;
import fr.quai.plan.Timetable;
import fr.quai.plan.Walks;
import fr.quai.store.Accounts;
import fr.quai.store.Accounts.Account;
import fr.quai.store.Disruptions;
import fr.quai.store.Disruptions.Disruption;
import fr.quai.store.Disruptions.Kind;
import fr.quai.store.Feeds;
import fr.quai.store.Json;
import io.vertx.core.Vertx;
import io.vertx.core.buffer.Buffer;
import io.vertx.core.file.OpenOptions;
import io.vertx.core.http.Cookie;
import io.vertx.core.http.CookieSameSite;
import io.vertx.core.http.HttpMethod;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import io.vertx.ext.web.handler.BodyHandler;
import io.vertx.ext.web.handler.StaticHandler;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Semaphore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Les adresses de l'API. Vert.x reçoit et envoie ; le travail se fait sur un fil virtuel par requête. */
public final class Api {
  private static final Logger LOG = LoggerFactory.getLogger(Api.class);
  private static final String COOKIE = "quai_session";
  private static final String CSP = "default-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; frame-ancestors 'none'; base-uri 'none'; form-action 'self'";
  private static final int LARGEST_FILE = 100_000_000;

  private interface Action {
    Object run(Request request) throws Exception;
  }

  private record Request(RoutingContext ctx, Account agent) {
    String path(String name) {
      return ctx.pathParam(name);
    }

    long id() {
      return ctx.pathParam("id").matches("\\d{1,18}") ? Long.parseLong(ctx.pathParam("id")) : -1;
    }

    String query(String name) {
      var value = ctx.queryParam(name);
      return value.isEmpty() ? "" : value.getFirst();
    }

    JsonNode body() {
      try {
        var node = ctx.body().buffer() == null ? null : Json.MAPPER.readTree(ctx.body().buffer().getBytes());
        if (node != null && node.isObject()) return node;
      } catch (IOException e) {
        // Même réponse que pour un corps absent.
      }
      throw new ApiException(400, "BAD_REQUEST", "Requête illisible.");
    }
  }

  private final Vertx vertx;
  private final ExecutorService threads;
  private final Accounts accounts;
  private final Feeds feeds;
  private final Disruptions disruptions;
  private final Network network;
  private final LiveUpdates live;
  private final AttemptLimiter limiter;
  private final boolean trustProxy;
  /** Autant de recherches à la fois que de cœurs : au-delà, elles se gêneraient. */
  private final Semaphore cores = new Semaphore(Runtime.getRuntime().availableProcessors(), true);
  private final Semaphore imports = new Semaphore(1);
  private volatile Atlas atlas;

  /** La carte du réseau, écrite une fois par version. */
  private record Atlas(long feed, Buffer json) {}

  public Api(Vertx vertx, ExecutorService threads, Accounts accounts, Feeds feeds, Disruptions disruptions, Network network, LiveUpdates live, int attempts, boolean trustProxy) {
    this.vertx = vertx;
    this.threads = threads;
    this.accounts = accounts;
    this.feeds = feeds;
    this.disruptions = disruptions;
    this.network = network;
    this.live = live;
    this.limiter = new AttemptLimiter(attempts);
    this.trustProxy = trustProxy;
  }

  public Router router() {
    var router = Router.router(vertx);
    router.route().handler(this::protect);
    router.get("/api/live").handler(live::open);
    router.post("/api/feeds").handler(this::upload);
    router.route("/api/*").handler(BodyHandler.create(false).setBodyLimit(64 * 1024));

    on(router, HttpMethod.GET, "/api/health", false, r -> Views.object("status", "UP"));
    on(router, HttpMethod.GET, "/api/network", false, r -> atlas());
    on(router, HttpMethod.GET, "/api/journeys", false, this::journeys);
    on(router, HttpMethod.GET, "/api/stations/:id/departures", false, this::departures);
    on(router, HttpMethod.GET, "/api/disruptions", false, r -> {
      var s = state();
      return s.disruptions.stream().map(d -> Views.notice(s.timetable, d)).filter(n -> r.agent != null || !n.unknown()).toList();
    });

    on(router, HttpMethod.GET, "/api/session", false, r -> r.agent == null ? Views.object() : r.agent);
    on(router, HttpMethod.POST, "/api/session", false, this::signIn);
    on(router, HttpMethod.DELETE, "/api/session", false, r -> {
      var cookie = r.ctx.request().getCookie(COOKIE);
      if (cookie != null) accounts.closeSession(cookie.getValue());
      r.ctx.response().addCookie(cookie("", 0, r.ctx));
      return null;
    });

    on(router, HttpMethod.POST, "/api/disruptions", true, r -> {
      disruptions.add(disruption(r.body()));
      network.refresh();
      return null;
    });
    on(router, HttpMethod.DELETE, "/api/disruptions/:id", true, r -> {
      disruptions.delete(r.id());
      network.refresh();
      return null;
    });
    on(router, HttpMethod.GET, "/api/lines/:id/trips", true, r -> {
      var t = state().timetable;
      int line = t.line(r.path("id"));
      if (line < 0) throw ApiException.notFound();
      return Views.trips(t, line, date(r.query("date")));
    });
    on(router, HttpMethod.GET, "/api/feeds", true, r -> feeds.all());
    on(router, HttpMethod.POST, "/api/feeds/:id/activate", true, r -> {
      feeds.activate(r.id());
      network.refresh();
      return null;
    });
    on(router, HttpMethod.DELETE, "/api/feeds/:id", true, r -> {
      feeds.delete(r.id());
      return null;
    });
    on(router, HttpMethod.GET, "/api/agents", true, r -> accounts.all());
    on(router, HttpMethod.POST, "/api/agents", true, r -> {
      var body = r.body();
      if (!accounts.create(text(body, "email"), text(body, "name"), text(body, "password"))) throw new ApiException(409, "TAKEN", "Cette adresse a déjà un compte.");
      return null;
    });
    on(router, HttpMethod.DELETE, "/api/agents/:id", true, r -> {
      accounts.remove(r.id(), r.agent.id());
      return null;
    });
    router.route("/api/*").handler(ctx -> fail(ctx, ApiException.notFound()));

    // L'interface. Toute autre adresse est une page, que l'application ouvre elle-même.
    router.get().handler(StaticHandler.create("public").setIndexPage("index.html").setCachingEnabled(false));
    router.get().handler(ctx -> {
      if (ctx.request().path().startsWith("/assets/")) ctx.response().setStatusCode(404).putHeader("Cache-Control", "no-store").end();
      else ctx.reroute("/index.html");
    });
    router.route().failureHandler(ctx -> fail(ctx, ctx.statusCode() == 413 ? new ApiException(413, "TOO_LARGE", "Envoi trop volumineux.") : ctx.failure() == null ? new ApiException(ctx.statusCode(), "REFUSED", "Requête refusée.") : ctx.failure()));
    return router;
  }

  // Passage de Vert.x à un fil virtuel, et retour

  private void on(Router router, HttpMethod method, String path, boolean agentOnly, Action action) {
    router.route(method, path).handler(ctx -> work(ctx, () -> {
      var agent = agent(ctx);
      if (agentOnly && agent == null) throw signedOut();
      return action.run(new Request(ctx, agent));
    }));
  }

  private void work(RoutingContext ctx, java.util.concurrent.Callable<Object> task) {
    var context = vertx.getOrCreateContext();
    threads.execute(() -> {
      try {
        var result = task.call();
        var body = result instanceof Buffer b ? b : result == null ? null : Buffer.buffer(Json.write(result));
        context.runOnContext(x -> send(ctx, 200, body));
      } catch (Throwable e) {
        context.runOnContext(x -> fail(ctx, e));
      }
    });
  }

  private static void send(RoutingContext ctx, int status, Buffer body) {
    if (ctx.response().ended() || ctx.response().closed()) return;
    if (body == null) ctx.response().setStatusCode(204).end();
    else ctx.response().setStatusCode(status).putHeader("Content-Type", "application/json; charset=utf-8").end(body);
  }

  private static void fail(RoutingContext ctx, Throwable error) {
    var known = switch (error) {
      case ApiException e -> e;
      case GtfsException e -> ApiException.invalid(e.getMessage());
      default -> {
        LOG.error("{} {}", ctx.request().method(), ctx.request().path(), error);
        yield new ApiException(500, "INTERNAL", "Le serveur a rencontré un problème.");
      }
    };
    send(ctx, known.status(), Buffer.buffer(Json.write(Views.object("code", known.code(), "message", known.getMessage()))));
  }

  private void protect(RoutingContext ctx) {
    var path = ctx.request().path();
    var headers = ctx.response().headers();
    headers.set("Content-Security-Policy", CSP).set("X-Content-Type-Options", "nosniff").set("Referrer-Policy", "same-origin")
        // Les fichiers d'« assets » ont une empreinte dans leur nom : ils ne changent jamais.
        .set("Cache-Control", path.startsWith("/api") ? "no-store" : path.startsWith("/assets/") ? "public, max-age=31536000, immutable" : "no-cache");
    var method = ctx.request().method();
    if (method != HttpMethod.GET && method != HttpMethod.HEAD && foreign(ctx)) fail(ctx, new ApiException(403, "CROSS_SITE", "Requête refusée : elle vient d'un autre site."));
    else ctx.next();
  }

  /** Vrai si la requête est déclenchée par un autre site. Le navigateur, lui, ne ment pas sur ces en-têtes. */
  private static boolean foreign(RoutingContext ctx) {
    var site = ctx.request().getHeader("Sec-Fetch-Site");
    if (site != null) return !site.equals("same-origin") && !site.equals("none");
    var origin = ctx.request().getHeader("Origin");
    if (origin == null) return false;
    try {
      return !String.valueOf(ctx.request().getHeader("Host")).equalsIgnoreCase(URI.create(origin).getRawAuthority());
    } catch (IllegalArgumentException e) {
      return true;
    }
  }

  // Agents

  private Account agent(RoutingContext ctx) {
    var cookie = ctx.request().getCookie(COOKIE);
    return cookie == null ? null : accounts.bySession(cookie.getValue()).orElse(null);
  }

  private static ApiException signedOut() {
    return new ApiException(401, "UNAUTHENTICATED", "Connectez-vous pour continuer.");
  }

  private Object signIn(Request r) {
    var forwarded = r.ctx.request().getHeader("X-Forwarded-For");
    // Le proxy ajoute l'adresse qu'il voit à la fin ; le début est écrit par le client.
    limiter.check(trustProxy && forwarded != null ? forwarded.substring(forwarded.lastIndexOf(',') + 1).strip() : r.ctx.request().remoteAddress().hostAddress());
    var account = accounts.authenticate(text(r.body(), "email"), text(r.body(), "password"));
    r.ctx.response().addCookie(cookie(accounts.openSession(account), Accounts.SESSION_DAYS * 86_400L, r.ctx));
    return account;
  }

  private Cookie cookie(String value, long seconds, RoutingContext ctx) {
    boolean https = ctx.request().isSSL() || trustProxy && "https".equals(ctx.request().getHeader("X-Forwarded-Proto"));
    return Cookie.cookie(COOKIE, value).setPath("/").setHttpOnly(true).setSameSite(CookieSameSite.LAX).setSecure(https).setMaxAge(seconds);
  }

  // Voyageurs

  private Network.State state() {
    var state = network.state();
    if (state == null) throw new ApiException(503, "NO_FEED", "Aucun horaire n'est encore en service.");
    return state;
  }

  private Buffer atlas() {
    var s = state();
    var known = atlas;
    if (known == null || known.feed != s.feed) atlas = known = new Atlas(s.feed, Buffer.buffer(Json.write(Views.map(s))));
    return known.json;
  }

  private Object journeys(Request r) throws InterruptedException {
    var s = state();
    var t = s.timetable;
    var from = place(t, r.query("from"), "De");
    var to = place(t, r.query("to"), "À");
    var at = time(t, r.query("at"));
    if (from.station() >= 0 && from.station() == to.station()) throw ApiException.invalid("Le départ et l'arrivée sont le même arrêt.");
    boolean arriveBy = r.query("by").equals("arrive");
    cores.acquire();
    try {
      var day = s.day(at.toLocalDate(), r.query("accessible").equals("true"));
      var answer = Planner.plan(day, from, to, (int) (at.toEpochSecond() - day.origin), arriveBy);
      var start = new Views.Point(from.station() >= 0 ? t.stations[from.station()].name() : "Point de départ", from.lat(), from.lon());
      var end = new Views.Point(to.station() >= 0 ? t.stations[to.station()].name() : "Point d'arrivée", to.lat(), to.lon());
      return Views.object("journeys", answer.journeys().stream().map(j -> Views.journey(day, j, start, end)).toList(), "walk", answer.stroll() < 0 ? null : answer.stroll(), "from", start, "to", end);
    } finally {
      cores.release();
    }
  }

  private Object departures(Request r) throws InterruptedException {
    var s = state();
    var t = s.timetable;
    int station = t.station(r.path("id"));
    if (station < 0) throw ApiException.notFound();
    var at = time(t, r.query("at"));
    cores.acquire();
    try {
      var day = s.day(at.toLocalDate(), false);
      var list = day.departures(t.stations[station].stops(), (int) (at.toEpochSecond() - day.origin), 30);
      return Views.object("name", t.stations[station].name(), "departures", list.stream().map(d -> Views.departure(day, d)).toList());
    } finally {
      cores.release();
    }
  }

  /** « stop:identifiant » ou « latitude,longitude ». */
  private static Planner.Place place(Timetable t, String text, String field) {
    if (text.startsWith("stop:")) {
      int station = t.station(text.substring(5));
      if (station < 0) throw ApiException.invalid(field + " : cet arrêt n'existe pas ou plus.");
      return new Planner.Place(station, t.stations[station].lat(), t.stations[station].lon());
    }
    if (!text.matches("-?\\d{1,2}(\\.\\d{1,8})?,-?\\d{1,3}(\\.\\d{1,8})?")) throw ApiException.invalid(field + " : choisissez un arrêt ou un point sur la carte.");
    var parts = text.split(",");
    return new Planner.Place(-1, Double.parseDouble(parts[0]), Double.parseDouble(parts[1]));
  }

  /** Heure locale du réseau ; vide : maintenant. */
  private static ZonedDateTime time(Timetable t, String text) {
    try {
      var at = text.isEmpty() ? ZonedDateTime.now(t.zone) : LocalDateTime.parse(text).atZone(t.zone);
      if (at.toLocalDate().isBefore(t.starts) || at.toLocalDate().isAfter(t.ends)) throw ApiException.invalid("Les horaires connus vont du " + french(t.starts) + " au " + french(t.ends) + ".");
      return at;
    } catch (DateTimeException e) {
      throw ApiException.invalid("Date ou heure illisible.");
    }
  }

  private static String french(LocalDate date) {
    return date.format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/uuuu"));
  }

  // Exploitation

  private Disruption disruption(JsonNode body) {
    var t = state().timetable;
    Kind kind;
    try {
      kind = Kind.valueOf(text(body, "kind"));
    } catch (IllegalArgumentException e) {
      throw ApiException.invalid("Type de perturbation inconnu.");
    }
    var message = text(body, "message").strip();
    if (message.length() > 300) throw ApiException.invalid("Message : 300 caractères au plus.");
    if (kind == Kind.CANCEL || kind == Kind.DELAY) {
      var id = text(body, "trip");
      var day = date(text(body, "date"));
      int trip = t.trip(id);
      if (trip < 0 || !t.runs(trip, day)) throw ApiException.invalid("Cette course ne roule pas ce jour-là.");
      if (kind == Kind.CANCEL) return new Disruption(0, kind, id, day, null, null, null, null, null, null, message);
      int minutes = body.path("minutes").asInt();
      if (minutes < 1 || minutes > 600) throw ApiException.invalid("Retard : entre 1 et 600 minutes.");
      var from = text(body, "from");
      if (!from.isEmpty() && java.util.Arrays.stream(t.trips[trip].stops()).noneMatch(s -> t.stops[s].id().equals(from))) throw ApiException.invalid("Cette course ne passe pas à cet arrêt.");
      return new Disruption(0, kind, id, day, minutes, from.isEmpty() ? null : from, null, null, null, null, message);
    }
    var starts = local(t, text(body, "starts"));
    var ends = local(t, text(body, "ends"));
    if (!starts.isBefore(ends)) throw ApiException.invalid("La fin doit être après le début.");
    if (!ends.isAfter(ZonedDateTime.now())) throw ApiException.invalid("Cette période est déjà passée.");
    var station = text(body, "station");
    var line = text(body, "line");
    if (kind == Kind.CLOSE && t.station(station) < 0) throw ApiException.invalid("Choisissez l'arrêt fermé.");
    if (kind == Kind.INFO && message.isEmpty()) throw ApiException.invalid("Écrivez le message.");
    if (!line.isEmpty() && t.line(line) < 0) throw ApiException.invalid("Ligne inconnue.");
    return new Disruption(0, kind, null, null, null, null, kind == Kind.CLOSE ? station : null, kind == Kind.INFO && !line.isEmpty() ? line : null, starts.toEpochSecond(), ends.toEpochSecond(), message);
  }

  private static ZonedDateTime local(Timetable t, String text) {
    try {
      return LocalDateTime.parse(text).atZone(t.zone);
    } catch (DateTimeException e) {
      throw ApiException.invalid("Indiquez le début et la fin.");
    }
  }

  private static LocalDate date(String text) {
    try {
      return LocalDate.parse(text);
    } catch (DateTimeException e) {
      throw ApiException.invalid("Date illisible.");
    }
  }

  private static String text(JsonNode body, String name) {
    var node = body.path(name);
    var value = node.isTextual() ? node.textValue() : "";
    if (value.indexOf('\0') >= 0) throw ApiException.invalid("Caractère interdit dans le texte.");
    return value;
  }

  /** Reçoit le fichier sur le disque, au fil de l'eau, après avoir vérifié qui l'envoie. */
  private void upload(RoutingContext ctx) {
    var request = ctx.request();
    request.pause();
    var context = vertx.getOrCreateContext();
    threads.execute(() -> {
      try {
        if (agent(ctx) == null) throw signedOut();
        if (!imports.tryAcquire()) throw new ApiException(409, "BUSY", "Un autre import est en cours. Réessayez dans un instant.");
        context.runOnContext(x -> receive(ctx));
      } catch (Throwable e) {
        context.runOnContext(x -> refuse(ctx, e));
      }
    });
  }

  private void receive(RoutingContext ctx) {
    var request = ctx.request();
    var files = vertx.fileSystem();
    files.createTempFile("quai", ".zip").compose(path -> files.open(path, new OpenOptions().setWrite(true)).compose(file -> {
      long[] size = {0};
      var done = io.vertx.core.Promise.<Void>promise();
      request.exceptionHandler(e -> done.tryFail(new ApiException(400, "INTERRUPTED", "Envoi interrompu.")));
      request.handler(part -> {
        size[0] += part.length();
        if (size[0] > LARGEST_FILE) {
          done.tryFail(new ApiException(413, "TOO_LARGE", "Fichier trop volumineux : 100 Mo au plus."));
          return;
        }
        file.write(part);
        if (file.writeQueueFull()) {
          request.pause();
          file.drainHandler(v -> request.resume());
        }
      });
      request.endHandler(v -> done.tryComplete());
      request.resume();
      return done.future().eventually(file::close);
    }).map(path).recover(e -> files.delete(path).transform(x -> io.vertx.core.Future.failedFuture(e))))
        .onSuccess(path -> work(ctx, () -> {
          try {
            var file = java.nio.file.Path.of(path);
            try {
              return Views.object("id", feeds.add(file));
            } finally {
              Files.deleteIfExists(file);
            }
          } finally {
            imports.release();
          }
        }))
        .onFailure(e -> {
          imports.release();
          refuse(ctx, e);
        });
  }

  /** Répond sans attendre la fin de l'envoi, puis ferme : le reste du fichier n'a plus d'intérêt. */
  private static void refuse(RoutingContext ctx, Throwable e) {
    ctx.response().putHeader("Connection", "close");
    fail(ctx, e);
    ctx.request().handler(x -> {}).resume();
  }
}
