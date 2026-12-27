package fr.carreau;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.net.http.WebSocket;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Serveur complet, vrai PostgreSQL, vraies connexions en direct. */
class ApiTest {
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static TestDatabase database;
  private static App app;
  private static int sequence;

  @BeforeAll
  static void start() {
    database = new TestDatabase();
    app = App.start(database.config(100_000));
  }

  @AfterAll
  static void stop() {
    app.close();
    database.close();
  }

  static class User {
    final CookieManager cookies = new CookieManager();
    final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();
    long id;

    static User register(String name) {
      var user = new User();
      var reply = user.send("POST", "/comptes", Map.of("email", "u" + ++sequence + "@example.test", "name", name, "password", "mot-de-passe-solide"));
      assertThat(reply.statusCode()).isEqualTo(200);
      user.id = body(reply).get("id").asLong();
      return user;
    }

    HttpResponse<String> send(String method, String path, Object body, String... headers) {
      var request = HttpRequest.newBuilder(URI.create("http://localhost:" + app.port() + "/api" + path))
          .method(method, body == null ? BodyPublishers.noBody() : BodyPublishers.ofString(JSON.writeValueAsString(body)));
      if (headers.length > 0) request.headers(headers);
      try {
        return http.send(request.build(), BodyHandlers.ofString());
      } catch (Exception e) {
        throw new IllegalStateException(e);
      }
    }

    long book(String title) {
      return body(send("POST", "/classeurs", Map.of("title", title))).get("id").asLong();
    }

    String link(long book, String role) {
      return body(send("POST", "/classeurs/" + book + "/liens", Map.of("role", role))).get("token").asString();
    }

    Live open(long book, String... headers) {
      return new Live(this, book, headers);
    }
  }

  /** Navigateur minimal : tient sa copie de la feuille à jour à partir des seuls messages reçus. */
  static class Live implements WebSocket.Listener {
    final LinkedBlockingQueue<JsonNode> inbox = new LinkedBlockingQueue<>();
    final CompletableFuture<Integer> closed = new CompletableFuture<>();
    final Map<String, String> screen = new HashMap<>();
    final List<JsonNode> undos = new ArrayList<>();
    final StringBuilder partial = new StringBuilder();
    final WebSocket socket;
    long version;
    JsonNode people;

    Live(User user, long book, String... headers) {
      try {
        var builder = HttpClient.newBuilder().cookieHandler(user.cookies).build().newWebSocketBuilder();
        for (int i = 0; i < headers.length; i += 2) builder.header(headers[i], headers[i + 1]);
        // Le client WebSocket de Java n'envoie pas les cookies tout seul.
        var cookie = user.cookies.getCookieStore().getCookies().stream().map(c -> c.getName() + "=" + c.getValue()).toList();
        if (!cookie.isEmpty()) builder.header("Cookie", String.join("; ", cookie));
        socket = builder.buildAsync(URI.create("ws://localhost:" + app.port() + "/api/classeurs/" + book + "/direct"), this).join();
      } catch (RuntimeException e) {
        throw new IllegalStateException(e);
      }
    }

    @Override
    public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
      partial.append(data);
      if (last) {
        inbox.add(JSON.readTree(partial.toString()));
        partial.setLength(0);
      }
      ws.request(1);
      return null;
    }

    @Override
    public CompletionStage<?> onClose(WebSocket ws, int code, String reason) {
      closed.complete(code);
      return null;
    }

    /** Applique les messages jusqu'à celui du type voulu, et le renvoie. */
    JsonNode until(String type) {
      try {
        while (true) {
          var message = inbox.poll(5, TimeUnit.SECONDS);
          if (message == null) throw new AssertionError("Aucun message « " + type + " » reçu");
          receive(message);
          if (message.get("type").asString().equals(type)) return message;
        }
      } catch (InterruptedException e) {
        throw new IllegalStateException(e);
      }
    }

    void untilVersion(long wanted) {
      while (version < wanted) {
        try {
          var message = inbox.poll(5, TimeUnit.SECONDS);
          assertThat(message).as("version %d attendue, %d reçue", wanted, version).isNotNull();
          receive(message);
        } catch (InterruptedException e) {
          throw new IllegalStateException(e);
        }
      }
    }

    private void receive(JsonNode m) {
      if (m.has("people")) people = m.get("people");
      if (!m.has("version")) return;
      if (m.get("type").asString().equals("state")) screen.clear();
      else if (!m.get("cells").isEmpty() || !m.get("structure").isNull()) assertThat(m.get("version").asLong()).isEqualTo(version + 1);
      version = m.get("version").asLong();
      if (m.has("undo") && !m.get("undo").isNull()) undos.add(m.get("undo"));
      if (m.has("structure") && !m.get("structure").isNull()) move(m.get("structure"));
      for (var cell : m.get("cells")) {
        var at = cell.get(0).asInt() + "," + cell.get(1).asInt();
        if (cell.get(2).asString().isEmpty()) screen.remove(at);
        else screen.put(at, cell.get(2).asString() + "→" + cell.get(3).asString());
      }
    }

    private void move(JsonNode s) {
      var moved = new HashMap<String, String>();
      int index = s.get("index").asInt();
      int count = s.get("count").asInt();
      int axis = s.get("axis").asString().equals("ROW") ? 0 : 1;
      screen.forEach((at, text) -> {
        var parts = at.split(",");
        int p = Integer.parseInt(parts[axis]);
        if (!s.get("insert").asBoolean() && p >= index && p < index + count) return;
        if (p >= index) p += s.get("insert").asBoolean() ? count : -count;
        parts[axis] = Integer.toString(p);
        moved.put(String.join(",", parts), text);
      });
      screen.clear();
      screen.putAll(moved);
    }

    Map<String, Object> edit(int row, int col, String input) {
      return Map.of("row", row, "col", col, "input", input);
    }

    UUID send(long base, Object structure, Object... edits) {
      var id = UUID.randomUUID();
      send(id, base, structure, List.of(edits));
      return id;
    }

    void send(UUID id, long base, Object structure, Object edits) {
      var operation = new HashMap<String, Object>(Map.of("id", id, "base", base, "edits", edits));
      operation.put("structure", structure);
      raw(Map.of("operation", operation));
    }

    void raw(Object message) {
      socket.sendText(JSON.writeValueAsString(message), true).join();
    }

    void close() {
      socket.sendClose(WebSocket.NORMAL_CLOSURE, "").join();
    }
  }

  private static JsonNode body(HttpResponse<String> response) {
    return JSON.readTree(response.body());
  }

  private static Map<String, Object> rows(boolean insert, int index, int count) {
    return Map.of("axis", "ROW", "insert", insert, "index", index, "count", count);
  }

  @Test
  void comptesEtSessions() {
    var anna = User.register("Anna");
    assertThat(body(anna.send("GET", "/session", null)).get("name").asString()).isEqualTo("Anna");
    var visitor = new User();
    assertThat(body(visitor.send("GET", "/session", null))).isEmpty();
    assertThat(visitor.send("GET", "/classeurs", null).statusCode()).isEqualTo(401);
    var email = "u" + sequence + "@example.test";
    assertThat(visitor.send("POST", "/session", Map.of("email", email, "password", "faux")).statusCode()).isEqualTo(401);
    assertThat(visitor.send("POST", "/session", Map.of("email", email.toUpperCase(), "password", "mot-de-passe-solide")).statusCode()).isEqualTo(200);
    assertThat(visitor.send("POST", "/comptes", Map.of("email", email, "name", "X", "password", "mot-de-passe-solide")).statusCode()).isEqualTo(409);
    assertThat(visitor.send("POST", "/comptes", Map.of("email", "a@b.fr", "name", "X", "password", "court")).statusCode()).isEqualTo(422);
    assertThat(visitor.send("POST", "/comptes", Map.of("email", "a@b.fr")).statusCode()).isEqualTo(422);
    assertThat(visitor.send("POST", "/session", "texte").statusCode()).isEqualTo(400);
    assertThat(visitor.send("DELETE", "/session", null).statusCode()).isEqualTo(204);
    assertThat(visitor.send("GET", "/classeurs", null).statusCode()).isEqualTo(401);
    assertThat(anna.send("POST", "/classeurs", Map.of("title", "x"), "Sec-Fetch-Site", "cross-site").statusCode()).isEqualTo(403);
    assertThat(anna.send("POST", "/classeurs", Map.of("title", "x"), "Origin", "https://ailleurs.test").statusCode()).isEqualTo(403);
    assertThat(anna.send("POST", "/classeurs", Map.of("title", "x".repeat(200_000))).statusCode()).isEqualTo(413);
    assertThat(anna.send("GET", "/inconnu", null).statusCode()).isEqualTo(404);
  }

  @Test
  void partageEtDroits() throws Exception {
    var anna = User.register("Anna");
    var ben = User.register("Ben");
    var cleo = User.register("Cléo");
    long book = anna.book("Budget");
    assertThat(ben.open(book).closed.get(10, TimeUnit.SECONDS)).isEqualTo(4003);
    assertThat(ben.send("GET", "/classeurs/" + book + "/export.csv", null).statusCode()).isEqualTo(404);

    var viewerLink = anna.link(book, "VIEWER");
    assertThat(ben.send("POST", "/invitations", Map.of("token", viewerLink)).statusCode()).isEqualTo(200);
    var ro = ben.open(book);
    ro.until("state");
    ro.send(0, null, ro.edit(0, 0, "interdit"));
    assertThat(ro.until("refused").get("code").asString()).isEqualTo("FORBIDDEN");
    for (var denied : List.of(ben.send("PATCH", "/classeurs/" + book, Map.of("title", "x")), ben.send("DELETE", "/classeurs/" + book, null), ben.send("GET", "/classeurs/" + book + "/membres", null),
        ben.send("POST", "/classeurs/" + book + "/liens", Map.of("role", "EDITOR")), ben.send("DELETE", "/classeurs/" + book + "/membres/" + anna.id, null))) {
      assertThat(denied.statusCode()).isEqualTo(403);
    }
    // Le lien de modification élargit le droit ; celui de lecture ne le réduit pas ensuite.
    var editorLink = anna.link(book, "EDITOR");
    ben.send("POST", "/invitations", Map.of("token", editorLink));
    ben.send("POST", "/invitations", Map.of("token", viewerLink));
    assertThat(body(ben.send("GET", "/classeurs", null)).get(0).get("role").asString()).isEqualTo("EDITOR");
    anna.send("POST", "/invitations", Map.of("token", viewerLink));
    assertThat(body(anna.send("GET", "/classeurs", null)).get(0).get("role").asString()).isEqualTo("OWNER");

    // Retirer Ben ferme son onglet, et l'ancien lien ne lui rouvre pas la porte.
    assertThat(anna.send("DELETE", "/classeurs/" + book + "/membres/" + ben.id, null).statusCode()).isEqualTo(204);
    assertThat(ro.closed.get(10, TimeUnit.SECONDS)).isEqualTo(4003);
    assertThat(ben.send("POST", "/invitations", Map.of("token", editorLink)).statusCode()).isEqualTo(404);
    assertThat(cleo.send("POST", "/invitations", Map.of("token", viewerLink)).statusCode()).isEqualTo(404);
    assertThat(anna.send("DELETE", "/classeurs/" + book + "/membres/" + anna.id, null).statusCode()).isEqualTo(422);

    var tab = anna.open(book);
    tab.until("state");
    assertThat(anna.send("DELETE", "/classeurs/" + book, null).statusCode()).isEqualTo(204);
    assertThat(tab.closed.get(10, TimeUnit.SECONDS)).isEqualTo(4003);
  }

  @Test
  void refuseLeDirectDepuisUnAutreSiteEtApresDeconnexion() throws Exception {
    var anna = User.register("Anna");
    long book = anna.book("Budget");
    assertThat(anna.open(book, "Origin", "https://ailleurs.test").closed.get(10, TimeUnit.SECONDS)).isEqualTo(4003);
    var tab = anna.open(book);
    tab.until("state");
    anna.send("DELETE", "/session", null);
    assertThat(tab.closed.get(10, TimeUnit.SECONDS)).isEqualTo(4003);
  }

  @Test
  void toutLeMondeVoitLesMemesValeurs() {
    var anna = User.register("Anna");
    var ben = User.register("Ben");
    long book = anna.book("Budget");
    ben.send("POST", "/invitations", Map.of("token", anna.link(book, "EDITOR")));
    var a = anna.open(book);
    a.until("state");
    var b = ben.open(book);
    b.until("state");
    a.send(0, null, a.edit(0, 0, "2"), a.edit(1, 0, "=A1*21"));
    b.untilVersion(1);
    assertThat(b.screen).containsEntry("1,0", "=A1*21→42");
    b.send(1, rows(true, 0, 2));
    a.untilVersion(2);
    b.untilVersion(2);
    assertThat(a.screen).isEqualTo(b.screen).containsEntry("3,0", "=A3*21→42");
    b.raw(Map.of("row", 4, "col", 1));
    a.until("people");
    while (a.people.get(1).get("row").asInt() != 4) a.until("people");
    assertThat(a.people.get(1).get("name").asString()).isEqualTo("Ben");

    // Tout le monde part, la feuille quitte la mémoire : elle se relit à l'identique.
    var seen = Map.copyOf(a.screen);
    a.close();
    b.close();
    var again = anna.open(book);
    again.until("state");
    assertThat(again.screen).isEqualTo(seen);
    assertThat(again.version).isEqualTo(2);
  }

  @Test
  void unRenvoiApresCoupureNeSAppliqueQuUneFois() {
    var anna = User.register("Anna");
    long book = anna.book("Budget");
    var a = anna.open(book);
    a.until("state");
    var id = UUID.randomUUID();
    a.send(id, 0, rows(true, 0, 1), List.of());
    a.until("accepted");
    a.close();
    var again = anna.open(book);
    again.until("state");
    again.send(id, 0, rows(true, 0, 1), List.of());
    assertThat(again.until("accepted").get("version").asLong()).isEqualTo(1);
    // Une saisie préparée avant la coupure trouve encore sa place, même si la feuille a quitté la mémoire.
    again.send(0, null, again.edit(4, 0, "x"));
    again.until("accepted");
    assertThat(again.screen).isEqualTo(Map.of("5,0", "x→x"));
  }

  @Test
  void colleEtAnnule() {
    var anna = User.register("Anna");
    var a = anna.open(anna.book("Budget"));
    a.until("state");
    a.send(0, null, a.edit(0, 0, "5"), a.edit(0, 1, "=A1*2"));
    a.until("accepted");
    a.send(1, null, Map.of("row", 3, "col", 1, "input", "=A1*2", "shiftRows", 3, "shiftCols", 0));
    a.until("accepted");
    assertThat(a.screen).containsEntry("3,1", "=A4*2→0");
    a.send(2, rows(false, 0, 1));
    a.until("accepted");
    assertThat(a.screen).isEqualTo(Map.of("2,1", "=A3*2→0"));
    var undo = a.undos.getLast();
    a.send(UUID.randomUUID(), 3, undo.get("structure"), undo.get("edits"));
    a.until("accepted");
    assertThat(a.screen).isEqualTo(Map.of("0,0", "5→5", "0,1", "=A1*2→10", "3,1", "=A4*2→0"));
  }

  @Test
  void refuseLesModificationsInvalides() {
    var anna = User.register("Anna");
    long book = anna.book("Budget");
    var a = anna.open(book);
    a.until("state");
    a.send(0, null, a.edit(2000, 0, "x"));
    assertThat(a.until("refused").get("code").asString()).isEqualTo("INVALID");
    a.send(0, null, a.edit(0, 0, "x".repeat(2001)));
    assertThat(a.until("refused").get("code").asString()).isEqualTo("INVALID");
    a.send(7, null, a.edit(0, 0, "x"));
    assertThat(a.until("refused").get("code").asString()).isEqualTo("INVALID");
    var heavy = new ArrayList<Object>();
    for (int i = 0; i < 200; i++) heavy.add(a.edit(i, 51, "=SOMME(A1:AY2000)"));
    a.send(0, null, heavy.toArray());
    assertThat(a.until("refused").get("code").asString()).isEqualTo("TOO_HEAVY");
    // Rien n'a été modifié, et la connexion reste utilisable.
    a.send(0, null, a.edit(0, 0, " =1+1\0 "));
    a.until("accepted");
    assertThat(a.screen).isEqualTo(Map.of("0,0", "=1+1→2"));
  }

  @Test
  void exporteEnNeutralisantLesFormulesDeguisees() {
    var anna = User.register("Anna");
    long book = anna.book("Budget d'été");
    var a = anna.open(book);
    a.until("state");
    a.send(0, null, a.edit(0, 0, "a;\"b\""), a.edit(0, 2, "-1 200,5"), a.edit(1, 1, "=\"=CMD()\""), a.edit(1, 2, "=C1*2"));
    a.until("accepted");
    var reply = anna.send("GET", "/classeurs/" + book + "/export.csv", null);
    assertThat(reply.body()).isEqualTo("\ufeff\"a;\"\"b\"\"\";;-1 200,5\r\n;'=CMD();-2401\r\n");
    assertThat(reply.headers().firstValue("Content-Disposition").orElseThrow()).contains("Budget%20d%27%C3%A9t%C3%A9.csv");
  }

  /** Une modification venue d'un autre serveur ne doit pas être écrasée par une copie en mémoire périmée. */
  @Test
  void reprendDepuisLaBaseSiElleAChangeAilleurs() throws Exception {
    var anna = User.register("Anna");
    long book = anna.book("Budget");
    var a = anna.open(book);
    a.until("state");
    try (var c = DriverManager.getConnection(database.url(), database.user[0], database.user[1]); var s = c.createStatement()) {
      s.execute("UPDATE book SET version = 1 WHERE id = " + book);
      s.execute("INSERT INTO cell VALUES (" + book + ", 0, 0, '10')");
      s.execute("INSERT INTO operation (book_id, version, op_id) VALUES (" + book + ", 1, gen_random_uuid())");
    }
    a.send(0, null, a.edit(1, 0, "=A1+1"));
    a.until("accepted");
    assertThat(a.screen).isEqualTo(Map.of("0,0", "10→10", "1,0", "=A1+1→11"));
  }

  /** Six personnes modifient, insèrent et suppriment sans s'attendre : tous les écrans finissent identiques à la base. */
  @Test
  void convergeSousDesModificationsSimultanees() throws Exception {
    var anna = User.register("Anna");
    long book = anna.book("Budget");
    var link = anna.link(book, "EDITOR");
    var tabs = new ArrayList<Live>();
    for (int i = 0; i < 6; i++) {
      var user = User.register("P" + i);
      user.send("POST", "/invitations", Map.of("token", link));
      var tab = user.open(book);
      tab.until("state");
      tabs.add(tab);
    }
    int each = 40;
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      var work = new ArrayList<Future<?>>();
      for (int i = 0; i < tabs.size(); i++) {
        var tab = tabs.get(i);
        var random = new SplittableRandom(i);
        work.add(pool.submit(() -> {
          int answered = 0;
          for (int n = 0; n < each; n++) {
            int row = random.nextInt(12);
            switch (random.nextInt(8)) {
              case 0 -> tab.send(tab.version, rows(true, row, 1));
              case 1 -> tab.send(tab.version, rows(false, row, 1));
              case 2, 3 -> tab.send(tab.version, null, tab.edit(row, 1, "=SOMME(A1:A" + (row + 1) + ")"));
              default -> tab.send(tab.version, null, tab.edit(row, 0, Integer.toString(random.nextInt(100))));
            }
            // Ne lit ses messages qu'une fois sur trois : la version connue est donc souvent en retard.
            if (n % 3 == 0) while (!tab.inbox.isEmpty()) if (List.of("accepted", "refused").contains(next(tab))) answered++;
          }
          while (answered < each) if (List.of("accepted", "refused").contains(next(tab))) answered++;
          return null;
        }));
      }
      for (var w : work) w.get();
    }
    var fresh = anna.open(book);
    fresh.until("state");
    assertThat(fresh.version).isGreaterThan(200);
    for (var tab : tabs) {
      tab.untilVersion(fresh.version);
      assertThat(tab.screen).isEqualTo(fresh.screen);
    }
    try (var c = DriverManager.getConnection(database.url(), database.user[0], database.user[1]); var s = c.createStatement(); var r = s.executeQuery("SELECT count(*) FROM cell WHERE book_id = " + book)) {
      r.next();
      assertThat(r.getInt(1)).isEqualTo(fresh.screen.size());
    }
  }

  private static String next(Live tab) throws InterruptedException {
    var message = tab.inbox.poll(5, TimeUnit.SECONDS);
    assertThat(message).isNotNull();
    tab.receive(message);
    return message.get("type").asString();
  }

  @Test
  void limiteLesTentatives() {
    try (var strict = App.start(database.config(3))) {
      var http = HttpClient.newHttpClient();
      var request = HttpRequest.newBuilder(URI.create("http://localhost:" + strict.port() + "/api/session")).POST(BodyPublishers.ofString("{\"email\":\"a@b.fr\",\"password\":\"x\"}")).build();
      var codes = new ArrayList<Integer>();
      for (int i = 0; i < 10; i++) codes.add(http.sendAsync(request, BodyHandlers.discarding()).join().statusCode());
      assertThat(codes).startsWith(401).contains(429);
    }
  }
}
