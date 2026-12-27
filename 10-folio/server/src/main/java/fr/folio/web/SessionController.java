package fr.folio.web;

import fr.folio.core.ApiException;
import fr.folio.core.Db;
import fr.folio.store.Accounts;
import io.micronaut.context.annotation.Value;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Delete;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.cookie.Cookie;
import io.micronaut.http.cookie.SameSite;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import io.micronaut.scheduling.annotation.Scheduled;
import java.time.Duration;
import java.util.Map;

@Controller("/api")
@ExecuteOn(TaskExecutors.BLOCKING)
class SessionController {
  record Login(String email, String password) {}

  record Registration(String email, String name, String password) {}

  private final Accounts accounts;
  private final Db db;
  private final AttemptLimiter limiter;
  private final boolean trustProxy;

  SessionController(Accounts accounts, Db db, @Value("${folio.attempts-per-minute}") int attempts, @Value("${folio.trust-proxy}") boolean trustProxy) {
    this.accounts = accounts;
    this.db = db;
    this.limiter = new AttemptLimiter(attempts);
    this.trustProxy = trustProxy;
  }

  @Get("/health")
  Map<String, String> health() {
    db.tx(tx -> tx.one("SELECT 1", r -> r.getInt(1)));
    return Map.of("status", "UP");
  }

  @Get("/session")
  Object session(HttpRequest<?> request) {
    return request.getAttribute(Security.USER).orElse(Map.of());
  }

  @Post("/session")
  HttpResponse<?> login(HttpRequest<?> request, @Body Login body) {
    limiter.check(address(request));
    return signIn(request, accounts.authenticate(given(body.email), given(body.password)));
  }

  @Post("/accounts")
  HttpResponse<?> register(HttpRequest<?> request, @Body Registration body) {
    limiter.check(address(request));
    return signIn(request, accounts.register(given(body.email), given(body.name), given(body.password)));
  }

  @Delete("/session")
  HttpResponse<?> logout(HttpRequest<?> request) {
    var token = Security.token(request);
    if (token != null) accounts.closeSession(token);
    return HttpResponse.noContent().cookie(cookie("", Duration.ZERO, request));
  }

  @Scheduled(fixedDelay = "1h")
  void purge() {
    accounts.purge();
  }

  static <T> T given(T value) {
    if (value == null) throw ApiException.invalid("Il manque une information.");
    return value;
  }

  private HttpResponse<?> signIn(HttpRequest<?> request, Accounts.Account account) {
    return HttpResponse.ok(account).cookie(cookie(accounts.openSession(account), Duration.ofDays(Accounts.SESSION_DAYS), request));
  }

  private Cookie cookie(String value, Duration age, HttpRequest<?> request) {
    return Cookie.of(Security.COOKIE, value).path("/").maxAge(age).httpOnly(true).sameSite(SameSite.Lax).secure(trustProxy && "https".equalsIgnoreCase(request.getHeaders().get("X-Forwarded-Proto")));
  }

  private String address(HttpRequest<?> request) {
    var forwarded = trustProxy ? request.getHeaders().get("X-Forwarded-For") : null;
    // La dernière adresse est celle qu'a vue le proxy ; les autres sont déclarées par le client.
    if (forwarded != null && !forwarded.isBlank()) return forwarded.substring(forwarded.lastIndexOf(',') + 1).strip();
    return request.getRemoteAddress().getAddress().getHostAddress();
  }
}
