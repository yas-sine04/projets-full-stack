package fr.pli.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.MissingNode;
import fr.pli.Db;
import fr.pli.Hub;
import fr.pli.Settings;
import fr.pli.mail.Accounts;
import fr.pli.mail.Mailbox;
import fr.pli.mail.Post;
import fr.pli.mail.Problem;
import fr.pli.trust.Dns;
import io.undertow.Undertow;
import io.undertow.UndertowOptions;
import io.undertow.server.HttpServerExchange;
import io.undertow.server.handlers.CookieImpl;
import io.undertow.util.Headers;
import io.undertow.util.HttpString;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.slf4j.LoggerFactory;

/** Le webmail et son API. */
public final class WebServer implements AutoCloseable {
  static final ObjectMapper JSON = new ObjectMapper().setDefaultPropertyInclusion(com.fasterxml.jackson.annotation.JsonInclude.Include.ALWAYS);
  static final String COOKIE = "pli";
  private static final String CSP = "default-src 'none'; script-src 'self'; style-src 'self'; font-src 'self'; img-src 'self' data:; connect-src 'self'; frame-src 'self'; form-action 'none'; base-uri 'none'; frame-ancestors 'none'";
  private static final Map<String, String> TYPES = Map.of("html", "text/html; charset=utf-8", "js", "text/javascript; charset=utf-8", "css", "text/css; charset=utf-8", "svg", "image/svg+xml", "woff2", "font/woff2");

  /** Une demande déjà vérifiée. who est nul seulement pour les routes ouvertes à tous. */
  static final class Request {
    final HttpServerExchange x;
    final List<String> path;
    Accounts.Account who;
    String token, ip;
    boolean https;
    private JsonNode body;
    Request(HttpServerExchange x, List<String> path) { this.x = x; this.path = path; }
    String query(String name) { var q = x.getQueryParameters().get(name); return q == null || q.isEmpty() ? null : q.getFirst(); }
    long id(int i) { try { return Long.parseLong(path.get(i)); } catch (NumberFormatException e) { throw Problem.missing("Introuvable."); } }
    JsonNode body() throws IOException {
      if (body == null) {
        try { body = JSON.readTree(x.getInputStream()); } catch (com.fasterxml.jackson.core.JsonProcessingException e) { throw Problem.bad("Demande illisible."); }
        if (body == null || body instanceof MissingNode || !body.isObject()) throw Problem.bad("Demande illisible.");
      }
      return body;
    }
    String text(String name) throws IOException { var n = body().path(name); return n.isTextual() ? n.asText() : ""; }
    void header(String name, String value) { x.getResponseHeaders().put(new HttpString(name), value); }
  }
  /** Rend l'objet à écrire en JSON, ou null si la réponse est déjà partie. */
  interface Handler { Object run(Request r) throws IOException; }
  record Route(String method, String[] path, boolean open, boolean admin, Handler handler) {}
  static final Object NOTHING = Map.of();

  private final Undertow server;
  private final Settings settings;
  private final Db db;
  private final Accounts accounts;
  private final Hub hub;
  private final List<Route> routes = new ArrayList<>();
  private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();

  public WebServer(Settings settings, Db db, Mailbox mailbox, Accounts accounts, Post post, Hub hub, Dns dns, Clock clock) {
    this.settings = settings;
    this.db = db;
    this.accounts = accounts;
    this.hub = hub;
    route("GET", "health", true, r -> db.one("SELECT 1", x -> Map.of("ok", true)));
    route("GET", "session", true, r -> r.who == null ? Map.of("signedIn", false) : Map.of("signedIn", true, "email", r.who.email(), "name", r.who.name(), "admin", r.who.admin()));
    route("POST", "session", true, r -> { var a = accounts.signIn(r.text("email"), r.text("password"), r.ip); cookie(r, accounts.open(a.id()), 30 * 86_400); return NOTHING; });
    route("DELETE", "session", true, r -> { if (r.token != null) accounts.close(r.token); cookie(r, "", 0); return NOTHING; });
    route("GET", "events", false, this::events);
    new MailApi(settings, db, mailbox, accounts, post).add(this);
    new SettingsApi(settings, db, accounts, dns, clock).add(this);
    server = Undertow.builder().addHttpListener(settings.httpPort(), "0.0.0.0").setServerOption(UndertowOptions.MAX_ENTITY_SIZE, settings.maxMessage() + 100_000L).setServerOption(UndertowOptions.NO_REQUEST_TIMEOUT, 60_000)
        .setHandler(x -> x.dispatch(threads, () -> handle(x))).build();
    server.start();
  }
  public int port() { return ((InetSocketAddress) server.getListenerInfo().getFirst().getAddress()).getPort(); }
  void route(String method, String path, boolean open, Handler h) { routes.add(new Route(method, path.split("/"), open, false, h)); }
  void admin(String method, String path, Handler h) { routes.add(new Route(method, path.split("/"), false, true, h)); }

  private void cookie(Request r, String value, int seconds) {
    r.x.setResponseCookie(new CookieImpl(COOKIE, value).setPath("/").setHttpOnly(true).setSecure(r.https).setMaxAge(seconds).setSameSiteMode("Lax"));
  }

  private void handle(HttpServerExchange x) {
    try {
      x.startBlocking();
      var h = x.getResponseHeaders();
      h.put(new HttpString("X-Content-Type-Options"), "nosniff").put(new HttpString("Referrer-Policy"), "no-referrer").put(new HttpString("Content-Security-Policy"), CSP);
      var path = x.getRequestPath();
      if (path.startsWith("/api/")) api(x, path.substring(5)); else file(x, path);
    } catch (Problem p) {
      error(x, p.status, p.code, p.getMessage());
    } catch (io.undertow.server.RequestTooBigException e) {
      error(x, 413, "TOO_BIG", "C'est trop gros : " + settings.maxMessage() / 1_048_576 + " Mo au plus.");
    } catch (IOException e) {
      LoggerFactory.getLogger(WebServer.class).debug("Connexion coupée : {}", e.toString());
    } catch (RuntimeException | StackOverflowError e) {
      LoggerFactory.getLogger(WebServer.class).error("{} {}", x.getRequestMethod(), x.getRequestPath(), e);
      error(x, 500, "BROKEN", "Le serveur a rencontré un problème.");
    } finally {
      x.endExchange();
    }
  }
  private static void error(HttpServerExchange x, int status, String code, String message) {
    if (x.isResponseStarted()) return;
    x.setStatusCode(status);
    try { json(x, Map.of("code", code, "message", message)); } catch (IOException e) { /* parti */ }
  }
  private static void json(HttpServerExchange x, Object o) throws IOException {
    x.getResponseHeaders().put(Headers.CONTENT_TYPE, "application/json").put(Headers.CACHE_CONTROL, "no-store");
    x.getOutputStream().write(JSON.writeValueAsBytes(o));
  }

  private void api(HttpServerExchange x, String path) throws IOException {
    var parts = List.of(path.split("/", -1));
    var method = x.getRequestMethod().toString();
    boolean known = false;
    for (var route : routes) {
      if (!matches(route.path, parts)) continue;
      known = true;
      if (!route.method.equals(method)) continue;
      var r = new Request(x, parts);
      r.ip = client(x);
      r.https = settings.trustProxy() && "https".equals(x.getRequestHeaders().getFirst("X-Forwarded-Proto"));
      var c = x.getRequestCookie(COOKIE);
      r.token = c == null || c.getValue().isEmpty() ? null : c.getValue();
      r.who = accounts.session(r.token);
      // Un autre site peut faire envoyer un formulaire par le navigateur, pas ces types-là.
      var type = x.getRequestHeaders().getFirst(Headers.CONTENT_TYPE);
      if (!method.equals("GET") && (type == null || !type.startsWith("application/json") && !type.startsWith("application/octet-stream"))) throw new Problem(415, "TYPE", "Type de contenu inattendu.");
      if (!route.open && r.who == null) throw new Problem(401, "SIGNED_OUT", "Reconnectez-vous.");
      if (route.admin && !r.who.admin()) throw new Problem(403, "ADMIN", "Réservé à l'administration.");
      var out = route.handler.run(r);
      if (out != null) json(x, out);
      return;
    }
    throw known ? new Problem(405, "METHOD", "Méthode inconnue.") : Problem.missing("Introuvable.");
  }
  private static boolean matches(String[] pattern, List<String> path) {
    if (pattern.length != path.size()) return false;
    for (int i = 0; i < pattern.length; i++) if (!pattern[i].equals("*") && !pattern[i].equals(path.get(i))) return false;
    return true;
  }
  private String client(HttpServerExchange x) {
    var forwarded = settings.trustProxy() ? x.getRequestHeaders().getFirst("X-Forwarded-For") : null;
    return forwarded != null ? forwarded.substring(forwarded.lastIndexOf(',') + 1).strip() : x.getSourceAddress().getAddress().getHostAddress();
  }

  /** Une ligne à chaque changement dans la boîte : la page recharge ce qu'elle montre. */
  private Object events(Request r) throws IOException {
    r.header("Content-Type", "text/event-stream");
    r.header("Cache-Control", "no-store");
    r.header("X-Accel-Buffering", "no");
    var signal = new Semaphore(0);
    var out = r.x.getOutputStream();
    try (var watch = hub.watch(r.who.id(), signal::release)) {
      out.write("retry: 3000\n\n".getBytes(StandardCharsets.UTF_8));
      out.flush();
      // Une session fermée ailleurs cesse d'écouter en moins d'une minute.
      while (accounts.session(r.token) != null) {
        boolean change = signal.tryAcquire(25, TimeUnit.SECONDS);
        if (change) { Thread.sleep(50); signal.drainPermits(); }
        out.write((change ? "data: change\n\n" : ": toujours là\n\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
      }
    } catch (IOException | RuntimeException e) {
      throw e;
    } catch (Exception e) {
      throw new IOException(e);
    }
    return null;
  }

  private void file(HttpServerExchange x, String path) throws IOException {
    if (path.contains("..") || path.contains("\\")) throw Problem.missing("Introuvable.");
    var name = path.equals("/") ? "/index.html" : path;
    var in = name.endsWith("/") ? null : getClass().getResourceAsStream("/public" + name);
    if (in == null) {
      if (name.substring(name.lastIndexOf('/')).contains(".")) throw Problem.missing("Introuvable.");
      name = "/index.html";
      in = getClass().getResourceAsStream("/public/index.html");
      if (in == null) throw Problem.missing("L'interface n'est pas compilée.");
    }
    try (var stream = in) {
      x.getResponseHeaders().put(Headers.CONTENT_TYPE, TYPES.getOrDefault(name.substring(name.lastIndexOf('.') + 1), "application/octet-stream")).put(Headers.CACHE_CONTROL, name.startsWith("/assets/") ? "public, max-age=31536000, immutable" : "no-cache");
      stream.transferTo(x.getOutputStream());
    }
  }
  @Override public void close() { server.stop(); threads.shutdownNow(); }
}
