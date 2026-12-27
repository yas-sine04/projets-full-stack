package fr.loupe;

import fr.loupe.account.Accounts;
import fr.loupe.account.Accounts.Account;
import fr.loupe.extract.Extractor;
import fr.loupe.extract.Type;
import fr.loupe.index.Searcher;
import fr.loupe.library.Collections;
import fr.loupe.library.Documents;
import fr.loupe.library.Extraction;
import fr.loupe.library.Indexer;
import fr.loupe.library.Role;
import fr.loupe.library.Search;
import io.helidon.common.buffers.DataReader;
import io.helidon.http.HeaderName;
import io.helidon.http.HeaderNames;
import io.helidon.http.HttpException;
import io.helidon.http.Method;
import io.helidon.http.Status;
import io.helidon.webserver.CloseConnectionException;
import io.helidon.webserver.WebServer;
import io.helidon.webserver.http.HttpRouting;
import io.helidon.webserver.http.ServerRequest;
import io.helidon.webserver.http.ServerResponse;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Assemble l'application : base, index, lecture des fichiers et API. */
public final class App implements AutoCloseable {
  private static final Logger LOG = LoggerFactory.getLogger(App.class);
  private static final String COOKIE = "loupe_session";
  private static final String CSP = "default-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; frame-ancestors 'none'; base-uri 'none'; form-action 'self'";
  private static final int MAX_JSON = 100_000;
  private static final HeaderName CONTENT_SECURITY_POLICY = HeaderNames.create("Content-Security-Policy");
  private static final HeaderName CONTENT_TYPE_OPTIONS = HeaderNames.create("X-Content-Type-Options");
  private static final HeaderName REFERRER_POLICY = HeaderNames.create("Referrer-Policy");
  private static final HeaderName FETCH_SITE = HeaderNames.create("Sec-Fetch-Site");
  private static final HeaderName FORWARDED_PROTO = HeaderNames.create("X-Forwarded-Proto");

  record Login(String email, String password) {}

  record Registration(String email, String name, String password) {}

  record NameBody(String name) {}

  record MemberBody(String email, Role role) {}

  record DocumentBody(String title, String day) {}

  private final Config config;
  private final Db db;
  private final Accounts accounts;
  private final Collections collections;
  private final Documents documents;
  private final Extraction extraction;
  private final Indexer indexer;
  private final Search search;
  private final AttemptLimiter limiter;
  private final ScheduledExecutorService cleaner = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().factory());
  private final WebServer server;

  private App(Config config) throws IOException {
    this.config = config;
    Files.createDirectories(config.data());
    db = new Db(config.databaseUrl(), config.databaseUser(), config.databasePassword());
    accounts = new Accounts(db, config.passwordIterations());
    collections = new Collections(db);
    indexer = new Indexer(db, config.data().resolve("index"));
    extraction = new Extraction(db, new Extractor(config.extractSeconds()), indexer::wake);
    documents = new Documents(db, config.data(), config.maxMegabytes(), extraction::wake);
    search = new Search(db, indexer.index(), collections, documents);
    limiter = new AttemptLimiter(config.attemptsPerMinute());
    if (config.demoData()) DemoData.create(accounts, collections, documents);
    extraction.start(documents, 2);
    server = WebServer.builder().port(config.port()).shutdownHook(false).routing(this::routes).build().start();
    cleaner.scheduleWithFixedDelay(this::clean, 0, 10, TimeUnit.MINUTES);
    LOG.info("Loupe écoute sur le port {}", server.port());
  }

  public static App start(Config config) {
    try {
      return new App(config);
    } catch (IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }

  public int port() {
    return server.port();
  }

  private void clean() {
    try {
      accounts.purge();
      documents.eraseRemoved();
    } catch (IOException | RuntimeException e) {
      LOG.warn("Nettoyage reporté", e);
    }
  }

  private interface Action {
    /** Valeur à renvoyer en JSON ; null pour une réponse vide. */
    Object run(ServerRequest request, ServerResponse response) throws Exception;
  }

  private interface OwnAction {
    Object run(ServerRequest request, long account) throws Exception;
  }

  private static io.helidon.webserver.http.Handler action(Action action) {
    return (request, response) -> {
      var value = action.run(request, response);
      if (value == null) response.status(Status.NO_CONTENT_204).send();
      else json(response, value);
    };
  }

  /** Action réservée à une personne connectée. */
  private io.helidon.webserver.http.Handler own(OwnAction action) {
    return action((request, response) -> action.run(request, account(request).id()));
  }

  private void routes(HttpRouting.Builder r) {
    r.addFilter((chain, request, response) -> {
      response.header(CONTENT_SECURITY_POLICY, CSP).header(CONTENT_TYPE_OPTIONS, "nosniff").header(REFERRER_POLICY, "same-origin");
      if (request.path().path().startsWith("/api")) response.header(HeaderNames.CACHE_CONTROL, "no-store");
      if (request.prologue().method() != Method.GET && request.prologue().method() != Method.HEAD && foreign(request)) throw new ApiException(403, "CROSS_SITE", "Requête refusée : elle vient d'un autre site.");
      chain.proceed();
    });

    r.get("/api/health", action((q, s) -> {
      db.tx(tx -> tx.one("SELECT 1", row -> row.getInt(1)));
      return Map.of("status", "UP");
    }));
    r.get("/api/session", action((q, s) -> accounts.bySession(cookie(q)).<Object>map(a -> a).orElse(Map.of())));
    r.post("/api/session", action((q, s) -> {
      limiter.check(address(q));
      var body = body(q, Login.class);
      return signIn(q, s, accounts.authenticate(given(body.email()), given(body.password())));
    }));
    r.post("/api/accounts", action((q, s) -> {
      limiter.check(address(q));
      var body = body(q, Registration.class);
      return signIn(q, s, accounts.register(given(body.email()), given(body.name()), given(body.password())));
    }));
    r.delete("/api/session", action((q, s) -> {
      var token = cookie(q);
      if (token != null) accounts.closeSession(token);
      s.header(HeaderNames.SET_COOKIE, COOKIE + "=; Path=/; Max-Age=0; HttpOnly; SameSite=Lax");
      return null;
    }));

    r.get("/api/collections", own((q, me) -> collections.list(me)));
    r.post("/api/collections", own((q, me) -> Map.of("id", collections.create(me, given(body(q, NameBody.class).name())))));
    r.patch("/api/collections/{id}", own((q, me) -> {
      collections.rename(id(q, "id"), me, given(body(q, NameBody.class).name()));
      return null;
    }));
    r.delete("/api/collections/{id}", own((q, me) -> {
      collections.delete(id(q, "id"), me);
      indexer.wake();
      return null;
    }));
    r.get("/api/collections/{id}/members", own((q, me) -> collections.members(id(q, "id"), me)));
    r.put("/api/collections/{id}/members", own((q, me) -> {
      var body = body(q, MemberBody.class);
      collections.setMember(id(q, "id"), me, given(body.email()), body.role());
      return null;
    }));
    r.delete("/api/collections/{id}/members/{member}", own((q, me) -> {
      collections.removeMember(id(q, "id"), me, id(q, "member"));
      return null;
    }));
    r.get("/api/collections/{id}/documents", own((q, me) -> documents.list(id(q, "id"), me, page(q))));
    r.post("/api/collections/{id}/documents", own((q, me) -> {
      try (var content = q.content().inputStream()) {
        return documents.add(id(q, "id"), me, parameter(q, "name"), content);
      } catch (DataReader.InsufficientDataAvailableException e) {
        // Un envoi abandonné en route est banal, et il n'y a plus personne à qui répondre.
        throw new CloseConnectionException("Envoi interrompu", e);
      }
    }));

    r.get("/api/documents/{id}", own((q, me) -> documents.get(id(q, "id"), me)));
    r.patch("/api/documents/{id}", own((q, me) -> {
      var body = body(q, DocumentBody.class);
      var changed = documents.edit(id(q, "id"), me, given(body.title()), day(body.day()));
      indexer.wake();
      return changed;
    }));
    r.delete("/api/documents/{id}", own((q, me) -> {
      documents.delete(id(q, "id"), me);
      indexer.wake();
      return null;
    }));
    r.post("/api/documents/{id}/retry", own((q, me) -> {
      documents.retry(id(q, "id"), me);
      return null;
    }));
    r.get("/api/documents/{id}/text", own((q, me) -> search.text(me, id(q, "id"), parameter(q, "q"))));
    r.get("/api/documents/{id}/similar", own((q, me) -> search.similar(me, id(q, "id"))));
    r.get("/api/documents/{id}/file", this::download);

    r.get("/api/search", own((q, me) -> search.search(me, new Search.Request(parameter(q, "q"), all(q, "collection", Long::valueOf), all(q, "type", Type::valueOf), all(q, "year", Integer::valueOf),
        parameter(q, "sort").equals("date") ? Searcher.Sort.DATE : Searcher.Sort.RELEVANCE, page(q)))));
    r.any("/api/*", (q, s) -> {
      throw new ApiException(404, "NOT_FOUND", "Adresse inconnue.");
    });
    r.get("/*", new Pages());

    r.error(ApiException.class, (q, s, e) -> json(s.status(e.status()), Map.of("code", e.code(), "message", e.getMessage())));
    r.error(HttpException.class, (q, s, e) -> json(s.status(e.status()), Map.of("code", "REFUSED", "message", "Requête refusée.")));
    r.error(Exception.class, (q, s, e) -> {
      LOG.error("{} {}", q.prologue().method(), q.path().path(), e);
      json(s.status(Status.INTERNAL_SERVER_ERROR_500), Map.of("code", "INTERNAL", "message", "Le serveur a rencontré un problème."));
    });
  }

  private void download(ServerRequest request, ServerResponse response) throws IOException {
    var file = documents.download(id(request, "id"), account(request).id());
    // Seul un PDF s'ouvre dans la page du navigateur. Un fichier HTML ouvert ici agirait au nom de la personne.
    boolean inline = file.type() == Type.PDF && !request.query().contains("download");
    var name = URLEncoder.encode(file.fileName(), StandardCharsets.UTF_8).replace("+", "%20");
    response.header(HeaderNames.CONTENT_TYPE, inline ? file.type().media : "application/octet-stream")
        .header(HeaderNames.CONTENT_DISPOSITION, (inline ? "inline" : "attachment") + "; filename*=UTF-8''" + name)
        .header(HeaderNames.CONTENT_LENGTH, Long.toString(file.size()));
    try (var in = Files.newInputStream(file.path()); var out = response.outputStream()) {
      in.transferTo(out);
    }
  }

  // Utilitaires

  private static void json(ServerResponse response, Object value) {
    response.header(HeaderNames.CONTENT_TYPE, "application/json; charset=utf-8").send(Json.write(value).getBytes(StandardCharsets.UTF_8));
  }

  private static <T> T body(ServerRequest request, Class<T> type) throws IOException {
    try (var in = request.content().inputStream()) {
      var bytes = in.readNBytes(MAX_JSON + 1);
      if (bytes.length > MAX_JSON) throw new ApiException(413, "TOO_LARGE", "Envoi trop volumineux.");
      return Json.read(new String(bytes, StandardCharsets.UTF_8), type);
    }
  }

  private static String given(String value) {
    if (value == null) throw ApiException.invalid("Il manque une information.");
    return value;
  }

  private static String parameter(ServerRequest request, String name) {
    var value = request.query().first(name).orElse("");
    if (value.length() > 1_000) throw ApiException.invalid("Texte trop long.");
    return value;
  }

  private static <T> Set<T> all(ServerRequest request, String name, Function<String, T> parse) {
    try {
      return request.query().all(name, List::of).stream().map(parse).collect(Collectors.toSet());
    } catch (IllegalArgumentException e) {
      throw ApiException.invalid("Filtre invalide.");
    }
  }

  private static int page(ServerRequest request) {
    try {
      return Integer.parseInt(request.query().first("page").orElse("1"));
    } catch (NumberFormatException e) {
      return 1;
    }
  }

  private static LocalDate day(String text) {
    try {
      return text == null || text.isBlank() ? null : LocalDate.parse(text);
    } catch (DateTimeParseException e) {
      throw ApiException.invalid("Date invalide.");
    }
  }

  private static long id(ServerRequest request, String name) {
    try {
      return Long.parseLong(request.path().pathParameters().get(name));
    } catch (NumberFormatException e) {
      throw ApiException.notFound();
    }
  }

  private static String cookie(ServerRequest request) {
    return request.headers().cookies().first(COOKIE).orElse(null);
  }

  private Account account(ServerRequest request) {
    return accounts.bySession(cookie(request)).orElseThrow(() -> new ApiException(401, "UNAUTHENTICATED", "Connectez-vous pour continuer."));
  }

  private String address(ServerRequest request) {
    if (config.trustProxy()) {
      // La dernière adresse est celle qu'a vue le proxy ; les autres sont déclarées par le client.
      var forwarded = request.headers().first(HeaderNames.X_FORWARDED_FOR).orElse("");
      if (!forwarded.isBlank()) return forwarded.substring(forwarded.lastIndexOf(',') + 1).strip();
    }
    return ((java.net.InetSocketAddress) request.remotePeer().address()).getAddress().getHostAddress();
  }

  private boolean secure(ServerRequest request) {
    return config.trustProxy() && request.headers().first(FORWARDED_PROTO).orElse("").equalsIgnoreCase("https");
  }

  private Account signIn(ServerRequest request, ServerResponse response, Account account) {
    response.header(HeaderNames.SET_COOKIE, COOKIE + "=" + accounts.openSession(account) + "; Path=/; Max-Age=" + Duration.ofDays(Accounts.SESSION_DAYS).toSeconds() + "; HttpOnly; SameSite=Lax" + (secure(request) ? "; Secure" : ""));
    return account;
  }

  /** Vrai si la requête est déclenchée par un autre site. Le navigateur, lui, ne ment pas sur ces en-têtes. */
  private static boolean foreign(ServerRequest request) {
    var site = request.headers().first(FETCH_SITE).orElse(null);
    if (site != null) return !site.equals("same-origin") && !site.equals("none");
    var origin = request.headers().first(HeaderNames.ORIGIN).orElse(null);
    if (origin == null) return false;
    try {
      return !request.authority().equalsIgnoreCase(URI.create(origin).getRawAuthority());
    } catch (IllegalArgumentException e) {
      return true;
    }
  }

  @Override
  public void close() {
    cleaner.shutdownNow();
    server.stop();
    extraction.close();
    indexer.close();
    db.close();
  }
}
