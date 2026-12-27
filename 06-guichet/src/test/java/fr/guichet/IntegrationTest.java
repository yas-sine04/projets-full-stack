package fr.guichet;

import static org.assertj.core.api.Assertions.assertThat;

import fr.guichet.org.Agent;
import fr.guichet.org.Organisations;
import fr.guichet.ticket.Tickets;
import java.net.CookieManager;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient.Redirect;
import java.net.http.HttpClient;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse.BodyHandlers;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;

/** Application complète sur un vrai PostgreSQL, avec une horloge que les tests avancent. Chaque test crée ses organisations. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@ContextConfiguration(initializers = TestDatabase.class)
@Import(IntegrationTest.TestClock.class)
@ActiveProfiles("test")
abstract class IntegrationTest {
  static final String PASSWORD = "mot-de-passe-solide";
  static final ZoneId PARIS = ZoneId.of("Europe/Paris");
  private static final AtomicInteger SEQUENCE = new AtomicInteger();

  static class ManualClock extends Clock {
    private volatile Instant now;

    void set(String paris) {
      now = LocalDateTime.parse(paris).atZone(PARIS).toInstant();
    }

    void advance(Duration by) {
      now = now.plus(by);
    }

    @Override
    public Instant instant() {
      return now;
    }

    @Override
    public ZoneId getZone() {
      return ZoneId.of("UTC");
    }

    @Override
    public Clock withZone(ZoneId zone) {
      throw new UnsupportedOperationException();
    }
  }

  @TestConfiguration
  static class TestClock {
    @Bean
    @Primary
    ManualClock manualClock() {
      return new ManualClock();
    }
  }

  @Autowired ManualClock clock;
  @Autowired Organisations organisations;
  @Autowired Tickets tickets;
  @Autowired Tenancy tenancy;
  @Autowired JdbcClient db;

  @BeforeEach
  void mondayMorning() {
    clock.set("2026-03-02T10:00"); // un lundi, ouvert de 9 h à 18 h
  }

  static String email() {
    return "personne" + SEQUENCE.incrementAndGet() + "@example.test";
  }

  Agent organisation(String name) {
    return organisations.register(name, "Europe/Paris", "Admin de " + name, email(), PASSWORD);
  }

  Agent colleague(Agent admin, String name) {
    return organisations.join(organisations.invite(admin, false), name, email(), PASSWORD);
  }

  Tickets.Created ticket(Agent of, String subject) {
    return tickets.create(of.orgId(), "Nadia", "nadia@example.test", subject, "Bonjour, " + subject);
  }

  static Instant paris(String local) {
    return LocalDateTime.parse(local).atZone(PARIS).toInstant();
  }

  /** Lance toutes les actions au même instant et renvoie leurs résultats ; une exception devient un résultat. */
  static List<Object> together(List<? extends Callable<?>> actions) throws Exception {
    var start = new CountDownLatch(1);
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      var futures = actions.stream().map(a -> pool.submit(() -> {
        start.await();
        try {
          return (Object) a.call();
        } catch (RuntimeException e) {
          return e;
        }
      })).toList();
      start.countDown();
      var results = new ArrayList<>();
      for (var future : futures) results.add(future.get());
      return results;
    }
  }

  private static final Pattern CSRF = Pattern.compile("name=\"_csrf\" value=\"([^\"]+)\"");
  @LocalServerPort int port;

  /** Navigateur sans JavaScript : cookies, redirections et jeton CSRF repris de la dernière page. */
  class Browser {
    final HttpClient http = HttpClient.newBuilder().cookieHandler(new CookieManager()).followRedirects(Redirect.NORMAL).build();
    String csrf = "";

    HttpResponse<String> get(String path, String... headers) {
      var request = HttpRequest.newBuilder(uri(path)).header("Accept", "text/html,*/*;q=0.8");
      if (headers.length > 0) request.headers(headers);
      return send(request.build());
    }

    HttpResponse<String> post(String path, Map<String, String> fields) {
      var body = fields.entrySet().stream().map(e -> e.getKey() + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8)).collect(Collectors.joining("&")) + "&_csrf=" + csrf;
      return send(HttpRequest.newBuilder(uri(path)).header("Accept", "text/html,*/*;q=0.8").header("Content-Type", "application/x-www-form-urlencoded").POST(BodyPublishers.ofString(body)).build());
    }

    private HttpResponse<String> send(HttpRequest request) {
      try {
        var response = http.send(request, BodyHandlers.ofString());
        var token = CSRF.matcher(response.body());
        if (token.find()) csrf = token.group(1);
        return response;
      } catch (Exception e) {
        throw new IllegalStateException(e);
      }
    }

    Browser signIn(Agent agent) {
      get("/connexion");
      assertThat(post("/connexion", Map.of("email", agent.email(), "password", PASSWORD)).uri().getPath()).isEqualTo("/demandes");
      return this;
    }
  }

  private URI uri(String path) {
    return path.startsWith("http") ? URI.create(path) : URI.create("http://localhost:" + port + path);
  }
}
