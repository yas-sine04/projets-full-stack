package fr.roque;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.CookieManager;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.time.Clock;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Le serveur entier, vu du réseau, avec les données de démonstration. */
class WebTest {
  static final ObjectMapper JSON = new ObjectMapper();
  static TestDatabase base;
  static App app;
  static int port;
  @BeforeAll static void open() throws IOException {
    base = new TestDatabase();
    try (var s = new ServerSocket(0)) { port = s.getLocalPort(); }
    app = new App(new App.Settings(port, base.url(), base.user[0], base.user[1], true, false), Clock.systemUTC());
    app.games.politeness = 0;
  }
  @AfterAll static void shut() { app.close(); base.close(); }

  static final class Browser {
    final HttpClient http = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
    final LinkedBlockingQueue<JsonNode> heard = new LinkedBlockingQueue<>();
    HttpResponse<String> raw(String method, String path, String type, String body) {
      try { return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).header("Content-Type", type).method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString()); }
      catch (IOException | InterruptedException e) { throw new IllegalStateException(e); }
    }
    JsonNode call(int status, String method, String path, Object body) {
      try { var r = raw(method, "/api/" + path, "application/json", body == null ? null : JSON.writeValueAsString(body)); assertThat(r.statusCode()).as(method + " " + path + " " + r.body()).isEqualTo(status); return JSON.readTree(r.body()); } catch (IOException e) { throw new IllegalStateException(e); }
    }
    JsonNode get(String path) { return call(200, "GET", path, null); }
    JsonNode post(String path, Object body) { return call(200, "POST", path, body); }
    WebSocket live(String origin) {
      var cookie = http.cookieHandler().map(h -> { try { return String.join("; ", h.get(URI.create("http://localhost:" + port + "/"), Map.of()).getOrDefault("Cookie", java.util.List.of())); } catch (IOException e) { throw new IllegalStateException(e); } }).orElse("");
      return HttpClient.newHttpClient().newWebSocketBuilder().header("Cookie", cookie).header("Origin", origin).buildAsync(URI.create("ws://localhost:" + port + "/api/live"), new WebSocket.Listener() {
        final StringBuilder part = new StringBuilder();
        @Override public CompletionStage<?> onText(WebSocket w, CharSequence data, boolean last) { part.append(data); if (last) { try { heard.add(JSON.readTree(part.toString())); } catch (IOException e) { throw new IllegalStateException(e); } part.setLength(0); } w.request(1); return null; }
        @Override public CompletionStage<?> onClose(WebSocket w, int code, String reason) { heard.add(JSON.createObjectNode().put("type", "closed")); return null; }
      }).join();
    }
    JsonNode wait(String type) { try { while (true) { var n = heard.poll(5, TimeUnit.SECONDS); assertThat(n).as("en attente de " + type).isNotNull(); if (n.path("type").asText().equals(type)) return n; } } catch (InterruptedException e) { throw new IllegalStateException(e); } }
  }
  static String here() { return "http://localhost:" + port; }

  @Test void deuxPassantsSeTrouventEtJouentEnDirect() {
    var a = new Browser(); var b = new Browser();
    a.post("guest", Map.of()); b.post("guest", Map.of());
    var wa = a.live(here()); b.live(here());
    a.wait("hello"); b.wait("hello");
    wa.sendText("{\"do\":\"watch\",\"topic\":\"lobby\"}", true);
    a.wait("watching");
    var wish = Map.of("minutes", 3, "increment", 0, "rated", false, "color", "white");
    assertThat(a.post("seeks", wish).path("game").isNull()).isTrue();
    assertThat(a.wait("seeks").path("seeks")).hasSize(1);
    var seek = b.get("lobby").path("seeks").path(0).path("id").asLong();
    var id = b.post("seeks/" + seek + "/join", Map.of()).path("game").asText();
    assertThat(a.wait("start").path("game").asText()).isEqualTo(id);
    wa.sendText("{\"do\":\"watch\",\"topic\":\"game:" + id + "\"}", true);
    a.wait("watching");
    a.post("games/" + id + "/moves", Map.of("ply", 0, "uci", "e2e4"));
    var m = a.wait("game");
    assertThat(m.path("last").path("san").asText()).isEqualTo("e4");
    assertThat(m.path("game").path("legal")).hasSize(20);
    assertThat(b.call(400, "POST", "games/" + id + "/moves", Map.of("ply", 1, "uci", "e7e4")).path("message").asText()).isEqualTo("Ce coup n'est pas permis.");
    b.post("games/" + id + "/moves", Map.of("ply", 1, "uci", "e7e5"));
    b.post("games/" + id + "/resign", Map.of());
    assertThat(a.get("games/" + id).path("status").asText()).isEqualTo("white");
    assertThat(a.raw("GET", "/api/games/" + id + "/pgn", "text/plain", null).body()).contains("1. e4", "1-0");
  }
  @Test void quiFermeSaPageQuitteLeSalon() throws Exception {
    var a = new Browser();
    a.post("guest", Map.of());
    var w = a.live(here());
    a.wait("hello");
    a.post("seeks", Map.of("minutes", 15, "increment", 10, "rated", false, "color", "any"));
    w.abort();
    for (int i = 0; i < 100 && a.get("lobby").path("seeks").toString().contains("15"); i++) Thread.sleep(30);
    assertThat(a.get("lobby").path("seeks").toString()).doesNotContain("15");
  }
  @Test void uneAutrePageWebNePeutPasEcouterNiAgir() {
    var a = new Browser();
    a.post("guest", Map.of());
    a.live("https://ailleurs.example");
    a.wait("closed");
    assertThat(a.raw("POST", "/api/seeks", "text/plain", "{}").statusCode()).isEqualTo(415);
    var home = a.raw("GET", "/api/session", "text/plain", null);
    assertThat(home.headers().firstValue("Cache-Control")).contains("no-store");
  }
  @Test void inesRetrouveSonClub() throws Exception {
    var a = new Browser();
    assertThat(a.call(401, "POST", "session", Map.of("name", "Inès", "password", "non")).path("code").asText()).isEqualTo("WRONG");
    a.post("session", Map.of("name", "inès", "password", "demo-roque-2026"));
    assertThat(a.get("session").path("ratings").path("blitz").path("games").asInt()).isGreaterThan(3);
    var profile = a.get("players/In%C3%A8s");
    assertThat(profile.path("history").size()).isGreaterThan(8);
    var list = a.get("players/In%C3%A8s/games").path("games");
    assertThat(list.toString()).contains("Morphy");
    assertThat(new Browser().get("players/In%C3%A8s/games").path("games").toString()).doesNotContain("Morphy");
    assertThat(a.get("position").path("played").size()).isGreaterThan(2);
    assertThat(a.get("position").path("legal")).hasSize(20);
    assertThat(a.get("leaders").path("blitz").size()).isGreaterThan(2);
    for (int i = 0; i < 400 && a.get("exercises").path("total").asInt() == 0; i++) Thread.sleep(50);
    var e = a.get("exercises").path("exercise");
    assertThat(a.post("exercises/" + e.path("id").asLong(), Map.of()).path("best").asText()).hasSizeBetween(4, 5);
    a.call(200, "DELETE", "session", Map.of());
    a.call(401, "GET", "exercises", null);
  }
  @Test void lesErreursRestentLisibles() {
    var a = new Browser();
    assertThat(a.call(404, "GET", "games/rien", null).path("message").asText()).isEqualTo("Cette partie n'existe pas.");
    assertThat(a.call(404, "GET", "nulle-part", null).path("message").asText()).isEqualTo("Cette adresse n'existe pas.");
    assertThat(a.call(400, "GET", "position?fen=bonjour", null).path("message").asText()).isNotBlank();
    a.call(401, "POST", "seeks", Map.of());
    a.post("guest", Map.of());
    a.call(400, "POST", "computer", Map.of("level", 12));
    a.call(400, "POST", "seeks", Map.of("minutes", 0.1, "increment", 0));
    a.call(403, "POST", "games", Map.of("pgn", "1. e4"));
    assertThat(a.raw("POST", "/api/seeks", "application/json", "{oups").statusCode()).isEqualTo(400);
    assertThat(a.raw("POST", "/api/seeks", "application/json", "x".repeat(2_000_000)).statusCode()).isEqualTo(413);
  }
  @Test void lOrdinateurJoueParLeReseau() throws Exception {
    var a = new Browser();
    a.post("guest", Map.of());
    var id = a.post("computer", Map.of("level", 2, "color", "black")).path("game").asText();
    for (int i = 0; i < 200 && a.get("games/" + id).path("count").asInt() == 0; i++) Thread.sleep(20);
    assertThat(a.get("games/" + id).path("turn").asText()).isEqualTo("black");
    assertThat(a.post("judge", Map.of("fen", "6k1/5ppp/8/8/8/8/8/R3K3 w - - 0 1")).path("line").path(0).asText()).isEqualTo("Ra8#");
  }
}
