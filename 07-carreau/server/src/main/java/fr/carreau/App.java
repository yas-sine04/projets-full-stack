package fr.carreau;

import fr.carreau.account.Accounts;
import fr.carreau.account.Accounts.Account;
import fr.carreau.book.Books;
import fr.carreau.book.Hub;
import fr.carreau.book.Hub.OperationMessage;
import fr.carreau.book.Role;
import io.javalin.Javalin;
import io.javalin.config.RoutesConfig;
import io.javalin.http.Context;
import io.javalin.http.Cookie;
import io.javalin.http.HttpResponseException;
import io.javalin.http.SameSite;
import io.javalin.http.staticfiles.Location;
import io.javalin.websocket.WsConfig;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.eclipse.jetty.server.ForwardedRequestCustomizer;
import org.eclipse.jetty.websocket.api.Callback;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Assemble l'application : pages, API et connexions en direct. */
public final class App implements AutoCloseable {
  private static final Logger LOG = LoggerFactory.getLogger(App.class);
  private static final String COOKIE = "carreau_session";
  private static final String CSP = "default-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; frame-ancestors 'none'; base-uri 'none'; form-action 'self'";

  record Login(String email, String password) {}

  record Registration(String email, String name, String password) {}

  record TitleBody(String title) {}

  record ShareBody(Role role) {}

  record JoinBody(String token) {}

  /** Message reçu en direct : une modification, ou la position du curseur. */
  record Incoming(OperationMessage operation, Integer row, Integer col) {}

  private final Config config;
  private final Db db;
  private final Accounts accounts;
  private final Books books;
  private final Hub hub;
  private final AttemptLimiter limiter;
  private final ScheduledExecutorService cleaner = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().factory());
  private final Javalin server;

  private App(Config config) {
    this.config = config;
    db = new Db(config.databaseUrl(), config.databaseUser(), config.databasePassword());
    accounts = new Accounts(db, config.passwordIterations());
    books = new Books(db);
    hub = new Hub(books);
    limiter = new AttemptLimiter(config.attemptsPerMinute());
    if (config.demoData()) DemoData.create(accounts, books);
    server = Javalin.create(c -> {
      c.startup.showJavalinBanner = false;
      c.http.maxRequestSize = 100_000;
      // Un message en direct peut contenir un grand collage.
      c.jetty.modifyWebSocketServletFactory(f -> {
        f.setMaxTextMessageSize(16_000_000);
        f.setIdleTimeout(Duration.ofMinutes(2));
      });
      if (config.trustProxy()) c.jetty.modifyHttpConfiguration(h -> h.addCustomizer(new ForwardedRequestCustomizer()));
      if (App.class.getResource("/public/index.html") != null) c.staticFiles.add("/public", Location.CLASSPATH);
      routes(c.routes);
    }).start(config.port());
    cleaner.scheduleWithFixedDelay(this::clean, 1, 60, TimeUnit.MINUTES);
  }

  public static App start(Config config) {
    return new App(config);
  }

  public int port() {
    return server.port();
  }

  private void clean() {
    try {
      accounts.purge();
      books.purgeJournal();
    } catch (RuntimeException e) {
      LOG.warn("Nettoyage reporté", e);
    }
  }

  private void routes(RoutesConfig r) {
    r.before(ctx -> {
      ctx.header("Content-Security-Policy", CSP).header("X-Content-Type-Options", "nosniff").header("Referrer-Policy", "same-origin");
      if (!ctx.method().name().matches("GET|HEAD") && foreign(ctx)) throw new ApiException(403, "CROSS_SITE", "Requête refusée : elle vient d'un autre site.");
    });
    r.before("/api/*", ctx -> ctx.header("Cache-Control", "no-store"));

    r.get("/api/sante", ctx -> {
      db.tx(tx -> tx.one("SELECT 1", row -> row.getInt(1)));
      json(ctx, Map.of("status", "UP"));
    });
    r.get("/api/session", ctx -> json(ctx, accounts.bySession(ctx.cookie(COOKIE)).<Object>map(a -> a).orElse(Map.of())));
    r.post("/api/session", ctx -> {
      limiter.check(ctx.ip());
      var body = Json.read(ctx.body(), Login.class);
      signIn(ctx, accounts.authenticate(given(body.email()), given(body.password())));
    });
    r.post("/api/comptes", ctx -> {
      limiter.check(ctx.ip());
      var body = Json.read(ctx.body(), Registration.class);
      signIn(ctx, accounts.register(given(body.email()), given(body.name()), given(body.password())));
    });
    r.delete("/api/session", ctx -> {
      var token = ctx.cookie(COOKIE);
      if (token != null) {
        accounts.closeSession(token);
        hub.signedOut(Tokens.hash(token));
      }
      ctx.removeCookie(COOKIE);
      ctx.status(204);
    });

    r.get("/api/classeurs", ctx -> json(ctx, books.list(account(ctx).id())));
    r.post("/api/classeurs", ctx -> json(ctx, Map.of("id", books.create(account(ctx).id(), given(Json.read(ctx.body(), TitleBody.class).title()), Map.of()))));
    r.patch("/api/classeurs/{id}", ctx -> {
      var title = books.rename(id(ctx, "id"), account(ctx).id(), given(Json.read(ctx.body(), TitleBody.class).title()));
      hub.renamed(id(ctx, "id"), title);
      json(ctx, Map.of("title", title));
    });
    r.delete("/api/classeurs/{id}", ctx -> {
      books.delete(id(ctx, "id"), account(ctx).id());
      hub.removed(id(ctx, "id"), Optional.empty());
      ctx.status(204);
    });
    r.get("/api/classeurs/{id}/export.csv", ctx -> {
      long id = id(ctx, "id");
      books.role(id, account(ctx).id());
      var name = URLEncoder.encode(books.list(account(ctx).id()).stream().filter(b -> b.id() == id).findFirst().orElseThrow(ApiException::notFound).title(), StandardCharsets.UTF_8).replace("+", "%20");
      ctx.contentType("text/csv; charset=utf-8").header("Content-Disposition", "attachment; filename=\"classeur.csv\"; filename*=UTF-8''" + name + ".csv").result(hub.csv(id));
    });
    r.get("/api/classeurs/{id}/membres", ctx -> json(ctx, books.members(id(ctx, "id"), account(ctx).id())));
    r.delete("/api/classeurs/{id}/membres/{member}", ctx -> {
      books.removeMember(id(ctx, "id"), account(ctx).id(), id(ctx, "member"));
      hub.removed(id(ctx, "id"), Optional.of(id(ctx, "member")));
      ctx.status(204);
    });
    r.post("/api/classeurs/{id}/liens", ctx -> {
      var role = Json.read(ctx.body(), ShareBody.class).role();
      if (role == null) throw ApiException.invalid("Choisissez la modification ou la lecture.");
      json(ctx, Map.of("token", books.share(id(ctx, "id"), account(ctx).id(), role)));
    });
    r.post("/api/invitations", ctx -> {
      limiter.check(ctx.ip());
      json(ctx, Map.of("id", books.join(given(Json.read(ctx.body(), JoinBody.class).token()), account(ctx).id())));
    });
    // L'identité se vérifie avant l'ouverture : ensuite, la requête HTTP d'origine n'est plus lisible.
    r.wsBeforeUpgrade("/api/classeurs/{id}/direct", ctx -> {
      if (!foreign(ctx)) accounts.bySession(ctx.cookie(COOKIE)).ifPresent(a -> ctx.attribute("account", a));
    });
    r.ws("/api/classeurs/{id}/direct", this::live);
    r.get("/api/*", ctx -> {
      throw new ApiException(404, "NOT_FOUND", "Adresse inconnue.");
    });

    r.exception(ApiException.class, (e, ctx) -> json(ctx.status(e.status()), Map.of("code", e.code(), "message", e.getMessage())));
    r.exception(HttpResponseException.class, (e, ctx) -> json(ctx.status(e.getStatus()), Map.of("code", "REFUSED", "message", e.getStatus() == 413 ? "Envoi trop volumineux." : "Requête refusée.")));
    r.exception(Exception.class, (e, ctx) -> {
      LOG.error("{} {}", ctx.method(), ctx.path(), e);
      json(ctx.status(500), Map.of("code", "INTERNAL", "message", "Le serveur a rencontré un problème."));
    });
  }

  private void live(WsConfig ws) {
    ws.onConnect(ctx -> {
      Account account = ctx.attribute("account");
      if (account == null) {
        ctx.session.close(SocketClient.GONE, "Connectez-vous pour ouvrir ce classeur.", Callback.NOOP);
        return;
      }
      ctx.enableAutomaticPings(30, TimeUnit.SECONDS);
      var client = new SocketClient(ctx.session);
      ctx.attribute("client", client);
      try {
        ctx.attribute("connection", hub.connect(number(ctx.pathParam("id")), account, Tokens.hash(ctx.cookie(COOKIE)), client));
      } catch (ApiException e) {
        client.close(e.getMessage());
      }
    });
    ws.onMessage(ctx -> {
      Hub.Connection connection = ctx.attribute("connection");
      if (connection == null) return;
      var message = Json.read(ctx.message(), Incoming.class);
      if (message.operation() != null) hub.submit(connection, message.operation());
      else if (message.row() != null && message.col() != null) hub.moveCursor(connection, message.row(), message.col());
    });
    ws.onClose(ctx -> {
      Hub.Connection connection = ctx.attribute("connection");
      SocketClient client = ctx.attribute("client");
      if (connection != null) hub.disconnect(connection);
      if (client != null) client.stop();
    });
    ws.onError(ctx -> {
      // Un onglet fermé brutalement est banal ; tout le reste mérite d'être vu.
      if (ctx.error() instanceof IOException || ctx.error() instanceof TimeoutException) LOG.debug("Connexion interrompue", ctx.error());
      else LOG.warn("Erreur sur une connexion en direct", ctx.error());
    });
  }

  // Utilitaires

  private static void json(Context ctx, Object value) {
    ctx.contentType("application/json; charset=utf-8").result(Json.write(value));
  }

  private static String given(String value) {
    if (value == null) throw ApiException.invalid("Il manque une information.");
    return value;
  }

  private static long id(Context ctx, String name) {
    return number(ctx.pathParam(name));
  }

  private static long number(String text) {
    try {
      return Long.parseLong(text);
    } catch (NumberFormatException e) {
      throw ApiException.notFound();
    }
  }

  private Account account(Context ctx) {
    return accounts.bySession(ctx.cookie(COOKIE)).orElseThrow(() -> new ApiException(401, "UNAUTHENTICATED", "Connectez-vous pour continuer."));
  }

  private void signIn(Context ctx, Account account) {
    var cookie = new Cookie(COOKIE, accounts.openSession(account), "/", (int) Duration.ofDays(Accounts.SESSION_DAYS).toSeconds(), ctx.scheme().equals("https"));
    cookie.setHttpOnly(true);
    cookie.setSameSite(SameSite.LAX);
    ctx.cookie(cookie);
    json(ctx, account);
  }

  /** Vrai si la requête est déclenchée par un autre site. Le navigateur, lui, ne ment pas sur ces en-têtes. */
  private static boolean foreign(Context ctx) {
    var site = ctx.header("Sec-Fetch-Site");
    if (site != null) return !site.equals("same-origin") && !site.equals("none");
    var origin = ctx.header("Origin");
    if (origin == null) return false;
    try {
      var from = URI.create(origin);
      int port = from.getPort() >= 0 ? from.getPort() : "https".equals(from.getScheme()) ? 443 : 80;
      return !ctx.req().getServerName().equalsIgnoreCase(from.getHost()) || ctx.req().getServerPort() != port;
    } catch (IllegalArgumentException e) {
      return true;
    }
  }

  @Override
  public void close() {
    cleaner.shutdownNow();
    server.stop();
    db.close();
  }
}
