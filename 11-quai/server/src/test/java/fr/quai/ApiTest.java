package fr.quai;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Deux serveurs sur un même PostgreSQL, comme en production. */
class ApiTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final HttpClient HTTP = HttpClient.newHttpClient();
  private static final ZoneId ZONE = ZoneId.of("Europe/Paris");
  /** Un mardi à venir : toutes les lignes de semaine roulent. */
  private static final LocalDate TUESDAY = LocalDate.now(ZONE).plusDays(1).with(java.time.temporal.TemporalAdjusters.next(java.time.DayOfWeek.TUESDAY));
  private static TestDatabase database;
  private static App one;
  private static App two;
  private static String cookie;

  record Answer(int status, JsonNode body, HttpResponse<byte[]> raw) {
    String message() {
      return body.path("message").asText();
    }
  }

  @BeforeAll
  static void start() throws Exception {
    database = new TestDatabase();
    one = app(true);
    two = app(false);
    cookie = login("demo@demo.test", "demo-quai-2026").raw.headers().firstValue("Set-Cookie").orElseThrow().split(";")[0];
    clean();
  }

  private static App app(boolean demo) throws Exception {
    return new App(new App.Config(0, database.url(), database.user[0], database.user[1], 1000, 30, true, demo, "", ""));
  }

  @AfterAll
  static void stop() {
    one.close();
    two.close();
    database.close();
  }

  @AfterEach
  void reset() {
    clean();
  }

  private static void clean() {
    for (var d : agent("GET", "/api/disruptions", null).body) agent("DELETE", "/api/disruptions/" + d.get("id").asLong(), null);
  }

  private static Answer login(String email, String password) {
    return send(one, "POST", "/api/session", json(Map.of("email", email, "password", password)), "X-Forwarded-For", email);
  }

  private static byte[] json(Object value) {
    try {
      return JSON.writeValueAsBytes(value);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  private static Answer send(App app, String method, String path, byte[] body, String... headers) {
    try {
      var request = HttpRequest.newBuilder(URI.create("http://localhost:" + app.port() + path)).method(method, body == null ? BodyPublishers.noBody() : BodyPublishers.ofByteArray(body));
      if (headers.length > 0) request.headers(headers);
      var response = HTTP.send(request.build(), BodyHandlers.ofByteArray());
      return new Answer(response.statusCode(), response.body().length > 0 && response.body()[0] != '<' ? JSON.readTree(response.body()) : JSON.nullNode(), response);
    } catch (IOException | InterruptedException e) {
      throw new IllegalStateException(e);
    }
  }

  private static Answer agent(String method, String path, Object body) {
    return send(one, method, path, body == null ? null : body instanceof byte[] b ? b : json(body), "Cookie", cookie);
  }

  private static Answer get(App app, String path) {
    return send(app, "GET", path, null);
  }

  private static String stop(String name) {
    return URLEncoder.encode("stop:" + name, StandardCharsets.UTF_8);
  }

  private static JsonNode journeys(App app, String from, String to, String at, String more) {
    var answer = get(app, "/api/journeys?from=" + stop(from) + "&to=" + stop(to) + "&at=" + at + more);
    assertThat(answer.status).as(answer.message()).isEqualTo(200);
    return answer.body.get("journeys");
  }

  private static List<JsonNode> list(JsonNode node) {
    return StreamSupport.stream(node.spliterator(), false).toList();
  }

  private static LocalDateTime local(JsonNode seconds) {
    return LocalDateTime.ofInstant(Instant.ofEpochSecond(seconds.asLong()), ZONE);
  }

  private static void until(BooleanSupplier done) throws InterruptedException {
    long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
    while (!done.getAsBoolean()) {
      assertThat(System.nanoTime()).as("trop long").isLessThan(end);
      Thread.sleep(20);
    }
  }

  @Test
  void findsAJourneyAnyoneCanFollow() {
    var found = journeys(one, "Plage", "Les Vergers", TUESDAY + "T08:00", "");
    assertThat(found).isNotEmpty();
    for (var j : found) {
      assertThat(local(j.get("depart"))).isAfterOrEqualTo(TUESDAY.atTime(8, 0));
      long time = j.get("depart").asLong();
      for (var leg : j.get("legs")) {
        assertThat(leg.get("depart").asLong()).isGreaterThanOrEqualTo(time);
        time = leg.get("arrive").asLong();
        if (leg.get("mode").asText().equals("RIDE")) assertThat(leg.get("calls").size()).isGreaterThan(1);
      }
      assertThat(j.get("arrive").asLong()).isEqualTo(time);
    }
    for (var j : journeys(one, "Plage", "Les Vergers", TUESDAY + "T09:00", "&by=arrive")) assertThat(local(j.get("arrive"))).isBeforeOrEqualTo(TUESDAY.atTime(9, 0));
    // Depuis un point sur la carte, on commence par marcher.
    var station = list(get(one, "/api/network").body.get("stations")).stream().filter(s -> s.get("id").asText().equals("Stade")).findFirst().orElseThrow();
    var point = String.format(java.util.Locale.ROOT, "%.5f,%.5f", station.get("lat").asDouble() + 0.003, station.get("lon").asDouble());
    var legs = get(one, "/api/journeys?from=" + point + "&to=" + stop("Plateau") + "&at=" + TUESDAY + "T08:00").body.get("journeys").get(0).get("legs");
    assertThat(legs.get(0).get("mode").asText()).isEqualTo("WALK");
  }

  @Test
  void refusesUnclearQuestions() {
    for (var bad : List.of("from=x&to=" + stop("Plage"), "from=" + stop("Nulle part") + "&to=" + stop("Plage"), "from=" + stop("Plage") + "&to=" + stop("Plage"), "from=" + stop("Plage") + "&to=99,999", "from=" + stop("Plage") + "&to=" + stop("Stade") + "&at=demain",
        "from=" + stop("Plage") + "&to=" + stop("Stade") + "&at=1999-01-01T10:00", "")) {
      var answer = get(one, "/api/journeys?" + bad);
      if (bad.endsWith("99,999")) assertThat(answer.status).isEqualTo(200);
      else assertThat(answer.status).as(bad).isEqualTo(422);
    }
    assertThat(get(one, "/api/stations/rien/departures").status).isEqualTo(404);
    assertThat(get(one, "/api/rien").status).isEqualTo(404);
  }

  /** Une course supprimée, puis en retard, puis un arrêt fermé : la réponse change aussitôt, et sur l'autre serveur aussi. */
  @Test
  void disruptionsChangeTheAnswerOnEveryServer() throws Exception {
    var at = TUESDAY + "T10:00";
    var before = journeys(one, "Docks", "Filature", at, "").get(0);
    var ride = before.get("legs").get(0);
    var trip = ride.get("trip").asText();
    var date = ride.get("date").asText();
    assertThat(agent("POST", "/api/disruptions", Map.of("kind", "CANCEL", "trip", trip, "date", date)).status).isEqualTo(204);
    assertThat(journeys(one, "Docks", "Filature", at, "").toString()).doesNotContain("\"" + trip + "\"");
    until(() -> !journeys(two, "Docks", "Filature", at, "").toString().contains("\"" + trip + "\""));
    var board = get(one, "/api/stations/Docks/departures?at=" + at).body.get("departures");
    assertThat(list(board)).filteredOn(d -> d.get("trip").asText().equals(trip)).singleElement().satisfies(d -> assertThat(d.get("cancelled").asBoolean()).isTrue());

    // Un retard remplace la suppression : une course n'a qu'un état.
    assertThat(agent("POST", "/api/disruptions", Map.of("kind", "DELAY", "trip", trip, "date", date, "minutes", 4)).status).isEqualTo(204);
    assertThat(agent("GET", "/api/disruptions", null).body).hasSize(1);
    var late = list(journeys(one, "Docks", "Filature", at, "")).stream().filter(j -> j.toString().contains("\"" + trip + "\"")).findFirst().orElseThrow();
    assertThat(late.get("arrive").asLong() - before.get("arrive").asLong()).isEqualTo(240);
    assertThat(late.get("legs").get(0).get("late").asInt()).isEqualTo(240);

    assertThat(agent("POST", "/api/disruptions", Map.of("kind", "CLOSE", "station", "Filature", "starts", TUESDAY + "T00:00", "ends", TUESDAY + "T12:00")).status).isEqualTo(204);
    assertThat(list(journeys(one, "Docks", "Filature", at, ""))).allSatisfy(j -> assertThat(local(j.get("arrive"))).isAfterOrEqualTo(TUESDAY.atTime(12, 0)));
    assertThat(journeys(one, "Docks", "Halles", at, "")).isNotEmpty();
  }

  /** La base coupe l'écoute : elle reprend seule, et rien de ce qui s'est passé entre-temps n'est perdu. */
  @Test
  void recoversFromALostConnection() throws Exception {
    database.execute("SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE query = 'LISTEN quai' AND datname LIKE 'quai_test_%'");
    agent("POST", "/api/disruptions", Map.of("kind", "INFO", "message", "Pendant la coupure", "starts", TUESDAY + "T00:00", "ends", TUESDAY + "T12:00"));
    until(() -> get(two, "/api/disruptions").body.size() == 1);
    agent("POST", "/api/disruptions", Map.of("kind", "INFO", "message", "Après", "starts", TUESDAY + "T00:00", "ends", TUESDAY + "T12:00"));
    until(() -> get(two, "/api/disruptions").body.size() == 2);
  }

  @Test
  void browsersAreToldAtOnce() throws Exception {
    BlockingQueue<String> lines = new LinkedBlockingQueue<>();
    var stream = HTTP.sendAsync(HttpRequest.newBuilder(URI.create("http://localhost:" + two.port() + "/api/live")).header("Accept-Encoding", "gzip").build(), BodyHandlers.fromLineSubscriber(new java.util.concurrent.Flow.Subscriber<String>() {
      @Override public void onSubscribe(java.util.concurrent.Flow.Subscription s) { s.request(Long.MAX_VALUE); }
      @Override public void onNext(String line) { lines.add(line); }
      @Override public void onError(Throwable e) {}
      @Override public void onComplete() {}
    }));
    String line;
    do assertThat(line = lines.poll(5, TimeUnit.SECONDS)).isNotNull(); while (!line.equals("event: ready"));
    agent("POST", "/api/disruptions", Map.of("kind", "INFO", "line", "A", "message", "Test", "starts", TUESDAY + "T00:00", "ends", TUESDAY + "T12:00"));
    do assertThat(line = lines.poll(5, TimeUnit.SECONDS)).isNotNull(); while (!line.equals("event: change"));
    assertThat(get(two, "/api/disruptions").body.get(0).get("message").asText()).isEqualTo("Test");
    stream.cancel(true);
  }

  @Test
  void checksEveryDisruption() {
    var trip = agent("GET", "/api/lines/T2/trips?date=" + TUESDAY, null).body.get(0).get("id").asText();
    var sunday = TUESDAY.plusDays(5).toString();
    for (var bad : List.<Map<String, Object>>of(Map.of("kind", "X"), Map.of("kind", "CANCEL", "trip", "rien", "date", TUESDAY.toString()), Map.of("kind", "CANCEL", "trip", trip, "date", sunday), Map.of("kind", "DELAY", "trip", trip, "date", TUESDAY.toString(), "minutes", 0),
        Map.of("kind", "DELAY", "trip", trip, "date", TUESDAY.toString(), "minutes", 5, "from", "Plage/T1/0"), Map.of("kind", "CLOSE", "station", "Docks", "starts", TUESDAY + "T10:00", "ends", TUESDAY + "T09:00"), Map.of("kind", "CLOSE", "station", "Docks", "starts", "2020-01-01T10:00", "ends", "2020-01-02T10:00"),
        Map.of("kind", "INFO", "message", " ", "starts", TUESDAY + "T08:00", "ends", TUESDAY + "T09:00"))) assertThat(agent("POST", "/api/disruptions", bad).status).as(bad.toString()).isEqualTo(422);
    assertThat(agent("GET", "/api/disruptions", null).body).isEmpty();
  }

  @Test
  void newTimetablesAreCheckedThenServed() throws Exception {
    var file = Files.createTempFile("test", ".zip");
    Demo.write(file, LocalDate.now(ZONE), LocalDate.now(ZONE).plusDays(20));
    byte[] bytes = Files.readAllBytes(file);
    Files.delete(file);
    assertThat(send(one, "POST", "/api/feeds", bytes).status).isEqualTo(401);
    assertThat(agent("POST", "/api/feeds", "pas un zip".getBytes(StandardCharsets.UTF_8)).message()).contains("n'est pas une archive zip");
    long old = get(one, "/api/network").body.get("version").asLong();
    long id = agent("POST", "/api/feeds", bytes).body.get("id").asLong();
    assertThat(get(one, "/api/network").body.get("version").asLong()).isEqualTo(old);

    // Des voyageurs cherchent sans arrêt pendant le changement : aucune erreur.
    var stopped = new AtomicBoolean();
    var failures = new java.util.concurrent.atomic.AtomicInteger();
    var count = new java.util.concurrent.atomic.AtomicInteger();
    var threads = java.util.stream.IntStream.range(0, 4).mapToObj(i -> Thread.startVirtualThread(() -> {
      while (!stopped.get()) {
        if (get(i % 2 == 0 ? one : two, "/api/journeys?from=" + stop("Plage") + "&to=" + stop("Stade") + "&at=" + TUESDAY + "T08:00").status != 200) failures.incrementAndGet();
        count.incrementAndGet();
      }
    })).toList();
    assertThat(agent("DELETE", "/api/feeds/" + old, null).status).isEqualTo(422);
    assertThat(agent("POST", "/api/feeds/" + id + "/activate", null).status).isEqualTo(204);
    assertThat(get(one, "/api/network").body.get("version").asLong()).isEqualTo(id);
    until(() -> get(two, "/api/network").body.get("version").asLong() == id);
    assertThat(agent("POST", "/api/feeds/" + old + "/activate", null).status).isEqualTo(204);
    until(() -> get(two, "/api/network").body.get("version").asLong() == old);
    stopped.set(true);
    for (var t : threads) t.join();
    assertThat(failures).hasValue(0);
    assertThat(count.get()).isGreaterThan(4);
    assertThat(agent("DELETE", "/api/feeds/" + id, null).status).isEqualTo(204);
    assertThat(agent("GET", "/api/feeds", null).body).hasSize(1);
  }

  @Test
  void agentsOnly() {
    for (var path : List.of("GET /api/feeds", "GET /api/agents", "POST /api/disruptions", "DELETE /api/disruptions/1", "GET /api/lines/A/trips?date=" + TUESDAY, "POST /api/feeds/1/activate")) {
      var parts = path.split(" ");
      assertThat(send(one, parts[0], parts[1], parts[0].equals("POST") ? new byte[0] : null).status).as(path).isEqualTo(401);
    }
    assertThat(send(one, "DELETE", "/api/disruptions/1", null, "Cookie", cookie, "Origin", "https://ailleurs.test").status).isEqualTo(403);
    assertThat(agent("POST", "/api/agents", Map.of("email", "lou@exemple.test", "name", "Lou", "password", "mot-de-passe-solide")).status).isEqualTo(204);
    assertThat(agent("POST", "/api/agents", Map.of("email", "LOU@exemple.test", "name", "Lou", "password", "mot-de-passe-solide")).status).isEqualTo(409);
    var signed = login("lou@exemple.test", "mot-de-passe-solide");
    var header = signed.raw.headers().firstValue("Set-Cookie").orElseThrow();
    assertThat(header).containsIgnoringCase("HttpOnly").containsIgnoringCase("SameSite=Lax");
    var lou = header.split(";")[0];
    assertThat(send(one, "GET", "/api/feeds", null, "Cookie", lou).status).isEqualTo(200);
    var id = list(agent("GET", "/api/agents", null).body).stream().filter(a -> a.get("name").asText().equals("Lou")).findFirst().orElseThrow().get("id").asLong();
    assertThat(agent("DELETE", "/api/agents/" + id, null).status).isEqualTo(204);
    // Retirer quelqu'un ferme aussitôt ses sessions.
    assertThat(send(one, "GET", "/api/feeds", null, "Cookie", lou).status).isEqualTo(401);
    int last = 0;
    for (int i = 0; i < 31; i++) last = login("personne@exemple.test", "x").status;
    assertThat(last).isEqualTo(429);
  }

  @Test
  void servesThePagesSafely() {
    var page = get(one, "/agents/perturbations").raw;
    assertThat(page.statusCode()).isEqualTo(200);
    assertThat(new String(page.body(), StandardCharsets.UTF_8)).startsWith("<!doctype html>");
    assertThat(page.headers().firstValue("Content-Security-Policy").orElseThrow()).contains("default-src 'self'");
    assertThat(get(one, "/assets/rien.js").status).isEqualTo(404);
    assertThat(new String(get(one, "/..%2f..%2fapplication.properties").raw.body(), StandardCharsets.UTF_8)).doesNotContain("datasource");
    assertThat(agent("POST", "/api/agents", "[".getBytes(StandardCharsets.UTF_8)).status).isEqualTo(400);
    assertThat(agent("POST", "/api/agents", new byte[100_000]).status).isEqualTo(413);
  }
}
