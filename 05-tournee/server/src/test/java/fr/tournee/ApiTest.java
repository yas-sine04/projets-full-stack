package fr.tournee;

import static org.assertj.core.api.Assertions.assertThat;

import fr.tournee.solver.Problem;
import fr.tournee.solver.Solution;
import fr.tournee.solver.SolutionChecker;
import io.quarkus.test.common.QuarkusTestResource;
import io.quarkus.test.common.http.TestHTTPResource;
import io.quarkus.test.junit.QuarkusTest;
import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** L'application entière, interrogée en HTTP sur un vrai PostgreSQL. */
@QuarkusTest
@QuarkusTestResource(TestDatabase.class)
class ApiTest {
  private static final String PASSWORD = "mot-de-passe-solide";
  private static final AtomicInteger SEQUENCE = new AtomicInteger();
  private final JsonMapper json = JsonMapper.builder().build();

  @TestHTTPResource("/")
  URI base;

  record Reply(int status, JsonNode body) {
    String code() {
      return body.path("code").asString();
    }
  }

  class Client {
    final CookieManager cookies = new CookieManager();
    final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();

    Reply send(String method, String path, Object body, String... headers) {
      try {
        var response = http.send(request(method, path, body, headers), BodyHandlers.ofString());
        var text = response.body();
        return new Reply(response.statusCode(), text.startsWith("{") || text.startsWith("[") ? json.readTree(text) : json.createObjectNode());
      } catch (Exception e) {
        throw new IllegalStateException(e);
      }
    }

    private HttpRequest request(String method, String path, Object body, String... headers) {
      var request = HttpRequest.newBuilder(base.resolve(path)).timeout(Duration.ofSeconds(30))
          .method(method, body == null ? BodyPublishers.noBody() : BodyPublishers.ofString(body instanceof String s ? s : json.writeValueAsString(body)));
      if (body != null) request.header("Content-Type", "application/json");
      if (headers.length > 0) request.headers(headers);
      return request.build();
    }

    /** Lit le flux d'avancement jusqu'à ce que le serveur le ferme. */
    List<JsonNode> follow(long plan) {
      try {
        var response = http.send(request("GET", "/api/plans/" + plan + "/optimisation", null), BodyHandlers.ofLines());
        assertThat(response.statusCode()).isEqualTo(200);
        var events = new ArrayList<JsonNode>();
        response.body().filter(l -> l.startsWith("data:")).forEach(l -> events.add(json.readTree(l.substring(5))));
        return events;
      } catch (Exception e) {
        throw new IllegalStateException(e);
      }
    }

    JsonNode create(int stops, String name) {
      var reply = send("POST", "/api/plans", content(stops, name));
      assertThat(reply.status()).as(reply.body().toString()).isEqualTo(201);
      return reply.body();
    }

    Reply optimise(long plan, int seconds) {
      return send("POST", "/api/plans/" + plan + "/optimisation", Map.of("seconds", seconds));
    }
  }

  private Client signedIn() {
    var client = new Client();
    assertThat(client.send("POST", "/api/accounts", Map.of("email", "p" + SEQUENCE.incrementAndGet() + "@example.test", "password", PASSWORD)).status()).isEqualTo(201);
    return client;
  }

  private ObjectNode content(int stops, String name) {
    var root = json.createObjectNode().put("name", name).put("date", "2026-03-02").put("speedKmh", 30);
    root.putObject("depot").put("lat", 45.75).put("lon", 4.85);
    var vehicles = root.putArray("vehicles");
    for (int i = 0; i < 3; i++) vehicles.addObject().put("name", "V" + i).put("capacity", 1000).put("start", 480).put("end", 1200);
    var list = root.putArray("stops");
    for (int i = 0; i < stops; i++) {
      var stop = list.addObject().put("name", "Client " + i).put("demand", 1).put("service", 5).put("open", 480).put("close", 1140);
      stop.putObject("at").put("lat", 45.70 + (i * 37 % 100) / 1000.0).put("lon", 4.80 + (i * 61 % 100) / 1000.0);
    }
    return root;
  }

  private static List<String> states(List<JsonNode> events) {
    return events.stream().map(e -> e.path("state").asString()).distinct().toList();
  }

  // Comptes

  @Test
  void compteSessionEtDeconnexion() {
    var client = new Client();
    assertThat(client.send("GET", "/api/session", null).body().path("email").isNull()).isTrue();
    assertThat(client.send("GET", "/api/plans", null).status()).isEqualTo(401);
    assertThat(client.send("POST", "/api/accounts", Map.of("email", "Ana@example.test", "password", PASSWORD)).status()).isEqualTo(201);
    assertThat(client.send("GET", "/api/plans", null).status()).isEqualTo(200);
    var token = client.cookies.getCookieStore().getCookies().getFirst();
    assertThat(token.isHttpOnly()).isTrue();

    assertThat(client.send("DELETE", "/api/session", null).status()).isEqualTo(204);
    assertThat(new Client().send("GET", "/api/plans", null, "Cookie", "tournee_session=" + token.getValue()).status()).isEqualTo(401);

    assertThat(client.send("POST", "/api/session", Map.of("email", "ana@EXAMPLE.test", "password", PASSWORD)).status()).isEqualTo(200);
    var wrong = client.send("POST", "/api/session", Map.of("email", "ana@example.test", "password", "autre-mot-de-passe"));
    assertThat(wrong.status()).isEqualTo(401);
    assertThat(client.send("POST", "/api/session", Map.of("email", "inconnue@example.test", "password", "autre-mot-de-passe"))).isEqualTo(wrong);
    assertThat(client.send("POST", "/api/accounts", Map.of("email", "ANA@example.test", "password", PASSWORD)).code()).isEqualTo("EMAIL_TAKEN");
    assertThat(client.send("POST", "/api/accounts", Map.of("email", "b@example.test", "password", "court")).body().path("field").asString()).isEqualTo("password");
  }

  @Test
  void refuseLesEcrituresDUnAutreSite() {
    var client = signedIn();
    assertThat(client.send("POST", "/api/plans", content(1, "X"), "Sec-Fetch-Site", "cross-site").code()).isEqualTo("CROSS_SITE");
    assertThat(client.send("POST", "/api/plans", content(1, "X"), "Origin", "https://pirate.test").code()).isEqualTo("CROSS_SITE");
    assertThat(client.send("POST", "/api/plans", content(1, "X"), "Origin", "null").code()).isEqualTo("CROSS_SITE");
    assertThat(client.send("POST", "/api/plans", content(1, "X"), "Sec-Fetch-Site", "same-origin").status()).isEqualTo(201);
    assertThat(client.send("POST", "/api/plans", content(1, "X"), "Origin", "http://" + base.getAuthority()).status()).isEqualTo(201);
    assertThat(client.send("GET", "/api/plans", null).body().size()).isEqualTo(2);
  }

  // Journées

  @Test
  void enregistreEtProtegeDesModificationsConcurrentes() {
    var client = signedIn();
    var plan = client.create(3, "Lundi");
    long id = plan.path("id").asLong();
    var url = "/api/plans/" + id;
    assertThat(client.send("GET", url, null).body()).isEqualTo(plan);

    var first = client.send("PUT", url, Map.of("version", 0, "content", content(4, "Lundi bis")));
    assertThat(first.body().path("version").asInt()).isEqualTo(1);
    assertThat(client.send("PUT", url, Map.of("version", 0, "content", content(5, "Périmé"))).code()).isEqualTo("VERSION_CONFLICT");
    var summary = client.send("GET", "/api/plans", null).body().get(0);
    assertThat(summary.path("name").asString()).isEqualTo("Lundi bis");
    assertThat(summary.path("stops").asInt()).isEqualTo(4);
    assertThat(summary.path("meters").isNull()).isTrue();

    assertThat(client.send("DELETE", url, null).status()).isEqualTo(204);
    assertThat(client.send("GET", url, null).status()).isEqualTo(404);
  }

  @Test
  void laJourneeDUnAutreEstIntrouvable() {
    var id = signedIn().create(2, "Privée").path("id").asLong();
    var other = signedIn();
    var url = "/api/plans/" + id;
    assertThat(other.send("GET", url, null).status()).isEqualTo(404);
    assertThat(other.send("PUT", url, Map.of("version", 0, "content", content(1, "Volée"))).status()).isEqualTo(404);
    assertThat(other.send("DELETE", url, null).status()).isEqualTo(404);
    assertThat(other.optimise(id, 1).status()).isEqualTo(404);
    assertThat(other.send("DELETE", url + "/optimisation", null).status()).isEqualTo(404);
    assertThat(other.send("GET", url + "/optimisation", null).status()).isEqualTo(404);
    assertThat(other.send("GET", "/api/plans", null).body().size()).isZero();
  }

  @Test
  void refuseLesDonneesInvalidesEnDesignantLeChamp() {
    var client = signedIn();
    var bad = content(3, "X");
    ((ObjectNode) bad.path("stops").get(1)).put("open", 900).put("close", 800);
    var reply = client.send("POST", "/api/plans", bad);
    assertThat(reply.status()).isEqualTo(400);
    assertThat(reply.body().path("field").asString()).startsWith("stops[1]");
    assertThat(reply.body().path("message").asString()).isEqualTo("La fermeture doit suivre l'ouverture.");

    var far = content(1, "X");
    ((ObjectNode) far.path("depot")).put("lat", 120);
    assertThat(client.send("POST", "/api/plans", far).body().path("message").asString()).isEqualTo("Latitude invalide.");
    assertThat(client.send("POST", "/api/plans", content(301, "X")).status()).isEqualTo(400);
    assertThat(client.send("POST", "/api/plans", content(1, " ")).status()).isEqualTo(400);
    assertThat(client.send("POST", "/api/plans", content(1, "X").put("intrus", 1)).status()).isEqualTo(400);
    assertThat(client.send("POST", "/api/plans", "{pas du json").status()).isEqualTo(400);
    assertThat(client.send("GET", "/api/plans/abc", null).status()).isEqualTo(404);
    assertThat(client.send("GET", "/api/plans", null).body().size()).isZero();
  }

  // Calcul

  @Test
  void calculeSuitEtEnregistre() {
    var client = signedIn();
    long id = client.create(40, "Calcul").path("id").asLong();
    assertThat(client.optimise(id, 1).status()).isEqualTo(202);
    assertThat(client.optimise(id, 1).code()).isEqualTo("ALREADY_RUNNING");
    var events = client.follow(id);
    assertThat(states(events)).endsWith("DONE").doesNotContain("FAILED", "DISCARDED");
    var last = events.getLast();
    assertThat(last.path("iterations").asLong()).isPositive();
    assertThat(last.path("elapsedMillis").asLong()).isBetween(900L, 5000L);

    var saved = client.send("GET", "/api/plans/" + id, null).body();
    assertThat(saved.path("solution")).isEqualTo(last.path("solution"));
    // Contrôle indépendant, à partir de ce que voit le client.
    var c = saved.path("content");
    var problem = new Problem(new Problem.Point(c.path("depot").path("lat").asDouble(), c.path("depot").path("lon").asDouble()), 30,
        c.path("vehicles").valueStream().map(v -> new Problem.Vehicle(v.path("capacity").asInt(), v.path("start").asInt(), v.path("end").asInt())).toList(),
        c.path("stops").valueStream().map(s -> new Problem.Stop(new Problem.Point(s.path("at").path("lat").asDouble(), s.path("at").path("lon").asDouble()),
            s.path("demand").asInt(), s.path("service").asInt(), s.path("open").asInt(), s.path("close").asInt())).toList());
    SolutionChecker.check(problem, json.treeToValue(saved.path("solution"), Solution.class));
    assertThat(saved.path("solution").path("unassigned").size()).isZero();

    // Sans calcul en cours, le flux le dit et se ferme.
    assertThat(states(client.follow(id))).containsExactly("IDLE");
  }

  @Test
  void renommerGardeLesTourneesMaisPasModifierUneLivraison() {
    var client = signedIn();
    long id = client.create(5, "Avant").path("id").asLong();
    client.optimise(id, 1);
    client.follow(id);
    var renamed = client.send("PUT", "/api/plans/" + id, Map.of("version", 0, "content", content(5, "Après"))).body();
    assertThat(renamed.path("solution").isNull()).isFalse();
    var changed = content(5, "Après");
    ((ObjectNode) changed.path("stops").get(0)).put("service", 6);
    assertThat(client.send("PUT", "/api/plans/" + id, Map.of("version", 1, "content", changed)).body().path("solution").isNull()).isTrue();
  }

  @Test
  void arreterGardeLeMeilleurResultat() throws Exception {
    var client = signedIn();
    long id = client.create(60, "Arrêt").path("id").asLong();
    client.optimise(id, 60);
    var follow = CompletableFuture.supplyAsync(() -> client.follow(id));
    Thread.sleep(500);
    long begin = System.nanoTime();
    assertThat(client.send("DELETE", "/api/plans/" + id + "/optimisation", null).status()).isEqualTo(204);
    assertThat(states(follow.get())).endsWith("DONE");
    assertThat((System.nanoTime() - begin) / 1e9).isLessThan(5);
    assertThat(client.send("GET", "/api/plans/" + id, null).body().path("solution").isNull()).isFalse();
  }

  @Test
  void modifierPendantLeCalculJetteLeResultat() throws Exception {
    var client = signedIn();
    long id = client.create(60, "Avant").path("id").asLong();
    client.optimise(id, 60);
    var follow = CompletableFuture.supplyAsync(() -> client.follow(id));
    Thread.sleep(300);
    assertThat(client.send("PUT", "/api/plans/" + id, Map.of("version", 0, "content", content(10, "Après"))).status()).isEqualTo(200);
    assertThat(states(follow.get())).endsWith("DISCARDED");
    assertThat(client.send("GET", "/api/plans/" + id, null).body().path("solution").isNull()).isTrue();
  }

  @Test
  void refuseUnCalculInutileOuDeTrop() {
    var client = signedIn();
    long empty = client.create(0, "Vide").path("id").asLong();
    assertThat(client.optimise(empty, 1).code()).isEqualTo("NOTHING_TO_DO");
    long a = client.create(20, "A").path("id").asLong();
    long b = client.create(20, "B").path("id").asLong();
    long c = client.create(20, "C").path("id").asLong();
    assertThat(client.optimise(a, 0).status()).isEqualTo(400);
    assertThat(client.optimise(a, 121).status()).isEqualTo(400);
    assertThat(client.optimise(a, 60).status()).isEqualTo(202);
    assertThat(client.optimise(b, 60).status()).isEqualTo(202);
    assertThat(client.optimise(c, 60).code()).isEqualTo("TOO_MANY_JOBS");
    for (long id : List.of(a, b)) client.send("DELETE", "/api/plans/" + id + "/optimisation", null);
    assertThat(states(client.follow(a))).isSubsetOf("WAITING", "RUNNING", "DONE", "IDLE");
    assertThat(states(client.follow(b))).isSubsetOf("WAITING", "RUNNING", "DONE", "IDLE");
    assertThat(client.optimise(c, 1).status()).isEqualTo(202);
  }

  @Test
  void repondSurSaSante() {
    var client = new Client();
    assertThat(client.send("GET", "/q/health/ready", null).body().path("status").asString()).isEqualTo("UP");
    assertThat(client.send("GET", "/api/inconnu", null).status()).isEqualTo(404);
  }
}
