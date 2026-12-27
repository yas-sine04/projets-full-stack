package fr.comptoir;

import java.net.CookieManager;
import java.net.HttpCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Tests de bout en bout : vrai serveur HTTP, vraie base, vraies sessions et vrai contrôle CSRF. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@ContextConfiguration(initializers = TestDatabase.class)
@ActiveProfiles("test")
abstract class ApiTest {
  protected static final String PASSWORD = "mot-de-passe-solide";
  private static final AtomicInteger SEQUENCE = new AtomicInteger();

  @LocalServerPort int port;
  @Autowired protected JdbcClient db;
  @Autowired protected JsonMapper json;

  record Reply(int status, JsonNode body) {
    String code() {
      return body.path("code").asString();
    }
  }

  /** Un navigateur : ses cookies, et le jeton CSRF renvoyé en en-tête. */
  class Browser {
    final CookieManager cookies = new CookieManager();
    final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).connectTimeout(Duration.ofSeconds(10)).build();
    boolean sendCsrf = true;

    Reply get(String path) {
      return send("GET", path, null, Map.of());
    }

    Reply post(String path, Object body) {
      return send("POST", path, body, Map.of());
    }

    Reply send(String method, String path, Object body, Map<String, String> headers) {
      var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).timeout(Duration.ofSeconds(30))
          .header("Content-Type", "application/json")
          .method(method, body == null ? BodyPublishers.noBody()
              : body instanceof byte[] raw ? BodyPublishers.ofByteArray(raw) : BodyPublishers.ofString(json.writeValueAsString(body)));
      headers.forEach(request::header);
      if (sendCsrf) {
        cookie("XSRF-TOKEN").ifPresent(c -> request.header("X-XSRF-TOKEN", c));
      }
      try {
        var response = http.send(request.build(), BodyHandlers.ofString());
        var text = response.body();
        return new Reply(response.statusCode(), text.startsWith("{") || text.startsWith("[") ? json.readTree(text) : json.createObjectNode());
      } catch (Exception e) {
        throw new IllegalStateException(e);
      }
    }

    java.util.Optional<String> cookie(String name) {
      return cookies.getCookieStore().getCookies().stream().filter(c -> c.getName().equals(name)).map(HttpCookie::getValue).findFirst();
    }

    Reply order(UUID key, long total, long... productAndQuantity) {
      var items = new ArrayList<Map<String, Long>>();
      for (int i = 0; i < productAndQuantity.length; i += 2) {
        items.add(Map.of("productId", productAndQuantity[i], "quantity", productAndQuantity[i + 1]));
      }
      return send("POST", "/api/orders", Map.of("items", items, "expectedTotalCents", total), Map.of("Idempotency-Key", key.toString()));
    }
  }

  @BeforeEach
  void emptyDatabase() {
    db.sql("TRUNCATE account, product, customer_order, order_line, payment, payment_event, spring_session, spring_session_attributes RESTART IDENTITY").update();
  }

  Browser visitor() {
    var browser = new Browser();
    browser.get("/api/session"); // dépose le jeton CSRF
    return browser;
  }

  Browser customer() {
    var browser = visitor();
    var reply = browser.post("/api/accounts", Map.of("email", "client" + SEQUENCE.incrementAndGet() + "@example.test", "name", "Client", "password", PASSWORD));
    if (reply.status() != 201) throw new IllegalStateException(reply.toString());
    return browser;
  }

  Browser admin() {
    var browser = customer();
    var id = browser.get("/api/session").body().path("user").path("id").asLong();
    var email = db.sql("UPDATE account SET admin = true WHERE id = ? RETURNING email").param(id).query(String.class).single();
    browser.post("/api/session", Map.of("email", email, "password", PASSWORD)); // le rôle est lu à la connexion
    return browser;
  }

  long product(String name, long price, int stock) {
    return db.sql("INSERT INTO product (name, category, description, price_cents, stock, active, version) VALUES (?, 'Divers', '', ?, ?, true, 0) RETURNING id")
        .params(name, price, stock).query(Long.class).single();
  }

  int stock(long product) {
    return db.sql("SELECT stock FROM product WHERE id = ?").param(product).query(Integer.class).single();
  }

  String status(long order) {
    return db.sql("SELECT status FROM customer_order WHERE id = ?").param(order).query(String.class).single();
  }

  void makeOverdue(long order) {
    db.sql("UPDATE customer_order SET expires_at = ?::timestamptz WHERE id = ?").params(Instant.now().minusSeconds(60).toString(), order).update();
  }

  /** Lance toutes les actions au même instant et renvoie leurs résultats dans l'ordre. */
  static <T> List<T> together(List<? extends Callable<T>> actions) throws Exception {
    var start = new CountDownLatch(1);
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      var futures = actions.stream().map(a -> pool.submit(() -> {
        start.await();
        return a.call();
      })).toList();
      start.countDown();
      var results = new ArrayList<T>();
      for (var future : futures) results.add(future.get());
      return results;
    }
  }
}
