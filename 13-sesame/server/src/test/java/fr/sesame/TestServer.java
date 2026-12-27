package fr.sesame;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.dropwizard.testing.ConfigOverride;
import io.dropwizard.testing.DropwizardTestSupport;
import io.dropwizard.configuration.ResourceConfigurationSourceProvider;
import java.io.IOException;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.ServerSocket;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

/** Le vrai serveur sur un vrai PostgreSQL, avec une horloge que les essais avancent. Partagé par toutes les classes. */
public final class TestServer implements AutoCloseable {
  public static final ObjectMapper JSON = new ObjectMapper();
  public static final String PASSWORD = "mot de passe solide";
  private static TestServer running;

  private final TestDatabase database = new TestDatabase();
  private final DropwizardTestSupport<Settings> support;
  private final App app;
  private volatile Duration ahead = Duration.ZERO;
  final String address;

  public static TestServer get() { return running; }

  private TestServer() {
    int port;
    try (ServerSocket s = new ServerSocket(0)) { port = s.getLocalPort(); } catch (IOException e) { throw new IllegalStateException(e); }
    address = "http://localhost:" + port;
    app = new App(new Clock() {
      @Override public ZoneId getZone() { return ZoneOffset.UTC; }
      @Override public Clock withZone(ZoneId z) { return this; }
      @Override public Instant instant() { return Instant.now().plus(ahead); }
    });
    support = new DropwizardTestSupport<>(App.class, "sesame.yml", new ResourceConfigurationSourceProvider(),
      ConfigOverride.config("key", "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8="), ConfigOverride.config("address", address), ConfigOverride.config("trustProxy", "true"), ConfigOverride.config("demo", "false"),
      ConfigOverride.config("server.applicationConnectors[0].port", String.valueOf(port)),
      ConfigOverride.config("adminEmail", "chef@test.fr"), ConfigOverride.config("adminPassword", PASSWORD),
      ConfigOverride.config("database.url", database.url()), ConfigOverride.config("database.user", database.user[0]), ConfigOverride.config("database.password", database.user[1])) {
      @Override public App newApplication() { return app; }
    };
    try { support.before(); } catch (Exception e) { throw new IllegalStateException(e); }
  }

  public static final class Shared implements BeforeAllCallback {
    @Override
    public void beforeAll(ExtensionContext context) {
      context.getRoot().getStore(ExtensionContext.Namespace.GLOBAL).getOrComputeIfAbsent("serveur", k -> running = new TestServer(), TestServer.class);
    }
  }

  @Override
  public void close() {
    support.after();
    database.close();
  }

  public Core core() { return app.core(); }
  public String address() { return address; }
  public Duration ahead() { return ahead; }
  public void advance(Duration d) { ahead = ahead.plus(d); }

  public static String form(Map<String, String> values) {
    return values.entrySet().stream().map(e -> e.getKey() + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8)).collect(Collectors.joining("&"));
  }

  public static Map<String, String> query(String address) {
    Map<String, String> out = new HashMap<>();
    int at = address.indexOf('?');
    if (at >= 0) for (String p : address.substring(at + 1).split("&")) { String[] kv = p.split("=", 2); out.put(kv[0], URLDecoder.decode(kv[1], StandardCharsets.UTF_8)); }
    return out;
  }

  public record Answer(int status, String text, HttpResponse<String> raw) {
    public JsonNode json() { try { return JSON.readTree(text); } catch (IOException e) { throw new IllegalStateException(text, e); } }
    public String location() { return raw.headers().firstValue("Location").orElseThrow(() -> new AssertionError(status + " " + text)); }
    public Answer expect(int wanted) { if (status != wanted) throw new AssertionError("HTTP " + status + " au lieu de " + wanted + " : " + text); return this; }
  }

  /** Un navigateur avec ses cookies, qui ne suit pas les redirections pour qu'on puisse les regarder. */
  public final class Browser {
    private static int count;
    private final HttpClient http = HttpClient.newBuilder().cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).build();
    private final String ip = "10.0." + ++count / 250 + "." + count % 250;

    public Answer send(String method, String path, String type, String body, String... headers) {
      var b = HttpRequest.newBuilder(URI.create(path.startsWith("http") ? path : address + path)).header("X-Forwarded-For", ip).method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
      if (type != null) b.header("Content-Type", type);
      if (headers.length > 0) b.headers(headers);
      try {
        var r = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
        return new Answer(r.statusCode(), r.body(), r);
      } catch (IOException | InterruptedException e) {
        throw new IllegalStateException(e);
      }
    }

    public Answer get(String path) { return send("GET", path, null, null); }
    public Answer api(String method, String path, Object body) {
      try { return send(method, "/api" + path, "application/json", JSON.writeValueAsString(body == null ? Map.of() : body), "Origin", address, "Sec-Fetch-Site", "same-origin"); } catch (IOException e) { throw new IllegalStateException(e); }
    }
    public Browser signIn(String email) { api("POST", "/login", Map.of("email", email, "password", PASSWORD)).expect(200); return this; }
    public boolean signedIn() { return get("/api/session").json().has("me"); }
  }

  public Browser browser() { return new Browser(); }

  public Browser admin() { return browser().signIn("chef@test.fr"); }

  /** Un compte neuf avec le mot de passe commun. */
  public String person(String name, String... groups) {
    String email = name.toLowerCase().replaceAll("[^a-z]", "") + "-" + java.util.UUID.randomUUID().toString().substring(0, 8) + "@test.fr";
    Browser a = admin();
    for (String g : groups) a.api("POST", "/admin/groups", Map.of("name", g));
    var invited = a.api("POST", "/admin/users", Map.of("name", name, "email", email, "admin", false, "groups", List.of(groups))).expect(200).json();
    String link = invited.path("link").asText();
    browser().api("POST", "/links/" + link.substring(link.indexOf('#') + 1), Map.of("password", PASSWORD)).expect(200);
    return email;
  }

  public record Registered(String id, String secret) {}

  public Registered client(Map<String, Object> changes) {
    Map<String, Object> c = new HashMap<>(Map.of("name", "Essai", "secret", true, "redirectUris", List.of("https://app.test/retour"), "logoutUris", List.of("https://app.test/"), "everyone", true));
    c.putAll(changes);
    var made = admin().api("POST", "/admin/clients", c).expect(200).json();
    return new Registered(made.path("id").asText(), made.path("secret").isNull() ? null : made.path("secret").asText());
  }

  public List<String> tables() { return new ArrayList<>(core().db().withHandle(h -> h.createQuery("SELECT table_name FROM information_schema.tables WHERE table_schema = 'public'").mapTo(String.class).list())); }
}
