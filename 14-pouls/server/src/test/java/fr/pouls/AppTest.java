package fr.pouls;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Le serveur entier, par le réseau. L'heure est celle du test ; les alertes sont évaluées à la demande. */
class AppTest {
  private static final String PASSWORD = "un mot de passe";
  @TempDir Path folder;
  private final TestClock clock = new TestClock(1_767_225_600_000L);
  private final HttpClient http = HttpClient.newHttpClient();
  private App app;
  private String cookie = "";

  @BeforeEach void start() throws Exception { app = new App(new App.Settings(0, folder, PASSWORD, 30, false, false), clock); cookie = signIn(PASSWORD).headers().firstValue("set-cookie").orElseThrow().split(";")[0]; }
  @AfterEach void stop() throws Exception { app.close(); }

  private HttpResponse<String> send(String method, String path, String body, String... headers) throws Exception {
    var r = HttpRequest.newBuilder(URI.create("http://localhost:" + app.port() + path)).method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
    if (headers.length > 0) r.headers(headers);
    return http.send(r.build(), HttpResponse.BodyHandlers.ofString());
  }
  private HttpResponse<String> signIn(String password) throws Exception { return send("POST", "/api/session", "{\"password\":\"" + password + "\"}", "Content-Type", "application/json"); }
  private JsonNode console(String method, String path, String body, int status) throws Exception {
    var r = send(method, "/api" + path, body, "Content-Type", "application/json", "Cookie", cookie);
    assertThat(r.statusCode()).as(r.body()).isEqualTo(status);
    return StateFile.JSON.readTree(r.body());
  }
  private JsonNode query(String q) throws Exception { return console("GET", "/v1/query?query=" + URLEncoder.encode(q, StandardCharsets.UTF_8), null, 200).at("/data/result"); }
  private String token(boolean write) throws Exception { return "Bearer " + console("POST", "/tokens", "{\"name\":\"t\",\"write\":" + write + "}", 201).get("token").asText(); }
  private int push(String token, String text) throws Exception { return send("POST", "/api/v1/import?job=test", text, "Authorization", token).statusCode(); }
  private static void await(BooleanSupplier condition) throws InterruptedException { for (int i = 0; i < 100 && !condition.getAsBoolean(); i++) Thread.sleep(50); assertThat(condition.getAsBoolean()).isTrue(); }

  @Test void opensOnlyToTheRightPeople() throws Exception {
    for (var path : new String[] {"/api/dashboards", "/api/alerts", "/api/tokens", "/api/targets", "/api/hooks", "/api/storage", "/api/v1/query?query=up", "/api/v1/labels"}) assertThat(send("GET", path, null).statusCode()).as(path).isEqualTo(401);
    assertThat(send("GET", "/api/tokens", null, "Cookie", cookie.replaceFirst("\\d", "9")).statusCode()).isEqualTo(401);
    String reader = token(false), writer = token(true);
    assertThat(push(writer, "a 1\n")).isEqualTo(204);
    assertThat(push(reader, "a 1\n")).isEqualTo(403);
    assertThat(push("Bearer faux", "a 1\n")).isEqualTo(401);
    assertThat(send("GET", "/api/v1/query?query=a", null, "Authorization", reader).body()).contains("\"job\":\"test\"");
    assertThat(send("GET", "/api/v1/query?query=a", null, "Authorization", writer).statusCode()).isEqualTo(403);
    var basic = "Basic " + java.util.Base64.getEncoder().encodeToString(("x:" + reader.substring(7)).getBytes(StandardCharsets.UTF_8));
    assertThat(send("GET", "/api/v1/query?query=a", null, "Authorization", basic).statusCode()).isEqualTo(200);
    // Un jeton n'ouvre pas la console, et un formulaire venu d'ailleurs non plus.
    assertThat(send("GET", "/api/tokens", null, "Authorization", reader).statusCode()).isEqualTo(401);
    assertThat(send("POST", "/api/tokens", "{\"name\":\"t\"}", "Cookie", cookie, "Content-Type", "text/plain").statusCode()).isEqualTo(415);
    assertThat(Files.readString(folder.resolve("etat.json"))).doesNotContain(reader.substring(7), writer.substring(7));
    assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(folder.resolve("etat.json")))).isEqualTo("rw-------");
    for (int i = 0; i < 10; i++) assertThat(signIn("faux").statusCode()).isEqualTo(401);
    assertThat(signIn(PASSWORD).statusCode()).isEqualTo(429);
    clock.advance(6 * 60_000);
    assertThat(signIn(PASSWORD).statusCode()).isEqualTo(200);
  }

  @Test void alertsWaitFireAndResolve() throws Exception {
    var received = new ConcurrentLinkedQueue<JsonNode>();
    var signatures = new ConcurrentLinkedQueue<String>();
    var broken = new java.util.concurrent.atomic.AtomicBoolean(true);
    var hook = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
    hook.createContext("/", x -> {
      var body = new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
      if (!broken.get()) { received.add(StateFile.JSON.readTree(body)); signatures.add(x.getRequestHeaders().getFirst("Pouls-Signature") + " " + "sha256=" + hmac(body)); }
      x.sendResponseHeaders(broken.get() ? 503 : 204, -1);
      x.close();
    });
    hook.start();
    try {
      var writer = token(true);
      console("POST", "/hooks", "{\"name\":\"h\",\"url\":\"http://localhost:" + hook.getAddress().getPort() + "/\",\"secret\":\"clé\"}", 201);
      var rule = console("POST", "/rules", "{\"name\":\"Chaud\",\"query\":\"t > 30\",\"seconds\":60,\"severity\":\"CRITICAL\",\"message\":\"{piece} : {value} degrés\"}", 201);
      push(writer, "t{piece=\"cave\"} 12\nt{piece=\"toit\"} 41.26\n");
      app.alerts.evaluate();
      assertThat(app.state.get().alerts()).singleElement().matches(a -> !a.firing());
      // Un redémarrage pendant l'attente ne la remet pas à zéro.
      stop();
      app = new App(new App.Settings(0, folder, PASSWORD, 30, false, false), clock);
      clock.advance(60_000);
      push(writer, "t{piece=\"cave\"} 12\nt{piece=\"toit\"} 41.26\n");
      app.alerts.evaluate();
      app.alerts.evaluate();
      assertThat(query("ALERTS{alertstate=\"firing\"}").get(0).at("/metric/piece").asText()).isEqualTo("toit");
      assertThat(app.state.get().incidents()).singleElement().matches(i -> i.message().equals("toit : 41,3 degrés") && i.end() == 0);
      // Le destinataire est en panne : le message attend, même à travers un nouveau redémarrage.
      await(() -> app.state.get().notices().stream().anyMatch(n -> n.attempts() == 1));
      stop();
      broken.set(false);
      app = new App(new App.Settings(0, folder, PASSWORD, 30, false, false), clock);
      clock.advance(10_000);
      await(() -> app.state.get().notices().isEmpty());
      push(writer, "t{piece=\"toit\"} 20\n");
      app.alerts.evaluate();
      await(() -> received.size() == 2);
      assertThat(received.stream().map(n -> n.get("status").asText())).containsExactly("firing", "resolved");
      assertThat(signatures).allSatisfy(s -> assertThat(s.split(" ")[0]).isEqualTo(s.split(" ")[1]));
      assertThat(app.state.get().incidents()).singleElement().matches(i -> i.end() == clock.millis());
      // Une règle devenue fausse le dit, et ne déclare pas l'alerte terminée.
      push(writer, "t{piece=\"toit\"} 50\nt{piece=\"toit\",x=\"1\"} 50\n");
      clock.advance(60_000);
      var changed = StateFile.JSON.createObjectNode();
      changed.setAll((com.fasterxml.jackson.databind.node.ObjectNode) rule);
      changed.put("query", "t * on(piece) t");
      console("PUT", "/rules/" + rule.get("id").asText(), changed.toString(), 200);
      app.alerts.evaluate();
      assertThat(console("GET", "/alerts", null, 200).at("/rules/0/error").asText()).contains("Plusieurs séries");
    } finally {
      hook.stop(0);
    }
  }
  private static String hmac(String body) {
    try {
      var mac = javax.crypto.Mac.getInstance("HmacSHA256");
      mac.init(new javax.crypto.spec.SecretKeySpec("clé".getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
      return java.util.HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
    } catch (java.security.GeneralSecurityException e) { throw new IllegalStateException(e); }
  }

  @Test void scrapesAndNoticesDisappearances() throws Exception {
    var page = new AtomicReference<>("# TYPE a counter\na{x=\"1\"} 1\na{x=\"2\"} 2\n");
    var source = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
    source.createContext("/metrics", x -> { var b = page.get().getBytes(StandardCharsets.UTF_8); x.sendResponseHeaders(200, b.length); x.getResponseBody().write(b); x.close(); });
    source.start();
    int port = source.getAddress().getPort();
    try {
      console("POST", "/targets", "{\"job\":\"s\",\"url\":\"ftp://x/\",\"seconds\":10}", 400);
      var id = console("POST", "/targets", "{\"job\":\"s\",\"url\":\"http://localhost:" + port + "/metrics\",\"seconds\":10,\"labels\":{\"env\":\"test\"}}", 201).get("id").asText();
      // La première visite attend jusqu'à trois secondes, à l'heure du test.
      await(() -> { clock.advance(500); return up(1); });
      assertThat(query("a")).hasSize(2);
      assertThat(query("a{x=\"1\"}").get(0).get("metric").toString()).isEqualTo("{\"__name__\":\"a\",\"env\":\"test\",\"instance\":\"localhost:" + port + "\",\"job\":\"s\",\"x\":\"1\"}");
      // Une série qui ne revient pas s'arrête tout de suite, sans attendre cinq minutes.
      page.set("a{x=\"2\"} 3\n");
      clock.advance(10_000);
      await(() -> { try { return query("a").size() == 1; } catch (Exception e) { return false; } });
      source.stop(0);
      clock.advance(10_000);
      await(() -> up(0));
      assertThat(query("a")).isEmpty();
      assertThat(console("GET", "/targets", null, 200).at("/0/status/error").asText()).contains("refusée");
      console("DELETE", "/targets/" + id, "{}", 200);
      clock.advance(1);
      await(() -> { try { return query("up").isEmpty() || up(0); } catch (Exception e) { return false; } });
    } finally {
      source.stop(0);
    }
  }
  private boolean up(int value) { try { var r = query("up"); return r.size() == 1 && r.get(0).at("/value/1").asInt() == value; } catch (Exception e) { return false; } }

  @Test void twoEditorsDoNotOverwriteEachOther() throws Exception {
    var body = "{\"name\":\"T\",\"version\":%d,\"variables\":[],\"panels\":[{\"title\":\"P\",\"look\":\"LINES\",\"queries\":[{\"expr\":\"up\",\"legend\":\"\"}],\"unit\":\"\",\"width\":1}]}";
    var made = console("POST", "/dashboards", body.formatted(0), 201);
    var path = "/dashboards/" + made.get("id").asText();
    console("PUT", path, body.formatted(1), 200);
    assertThat(console("PUT", path, body.formatted(1), 409).get("message").asText()).contains("modifié ailleurs");
    console("PUT", path, body.formatted(2), 200);
    assertThat(console("GET", path, null, 200).get("version").asInt()).isEqualTo(3);
    console("POST", "/dashboards", "{\"name\":\"T\",\"panels\":[{\"title\":\"\"}]}", 400);
    console("POST", "/dashboards", "[1", 400);
    console("DELETE", path, "{}", 200);
    console("GET", path, null, 404);
  }
}
