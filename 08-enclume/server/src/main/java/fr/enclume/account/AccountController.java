package fr.enclume.account;

import fr.enclume.ApiException;
import fr.enclume.Settings;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
class AccountController {
  record Login(String login, String password) {}

  record Registration(String username, String email, String name, String password) {}

  record NewToken(String name, boolean canWrite) {}

  static final String COOKIE = "enclume_session";
  private final Accounts accounts;
  private final int limit;
  private final Map<String, Integer> attempts = new HashMap<>();
  private long minute;

  AccountController(Accounts accounts, Settings settings) {
    this.accounts = accounts;
    this.limit = settings.attemptsPerMinute();
  }

  @GetMapping("/session")
  Object current(Viewer viewer) {
    return viewer.account() == null ? Map.of() : viewer.account();
  }

  @PostMapping("/session")
  Account login(@RequestBody Login body, HttpServletRequest request, HttpServletResponse response) {
    limitAttempts(request.getRemoteAddr());
    return open(accounts.authenticate(given(body.login()), given(body.password())), request, response);
  }

  @PostMapping("/accounts")
  Account register(@RequestBody Registration body, HttpServletRequest request, HttpServletResponse response) {
    limitAttempts(request.getRemoteAddr());
    return open(accounts.register(given(body.username()), given(body.email()), given(body.name()), given(body.password())), request, response);
  }

  @DeleteMapping("/session")
  void logout(@CookieValue(name = COOKIE, required = false) String token, HttpServletRequest request, HttpServletResponse response) {
    if (token != null) accounts.closeSession(token);
    response.addHeader(HttpHeaders.SET_COOKIE, cookie("", Duration.ZERO, request));
  }

  @GetMapping("/tokens")
  List<Accounts.Token> tokens(Viewer viewer) {
    return accounts.tokens(viewer.requireSession());
  }

  @PostMapping("/tokens")
  Map<String, String> createToken(Viewer viewer, @RequestBody NewToken body) {
    return Map.of("token", accounts.createToken(viewer.requireSession(), given(body.name()), body.canWrite()));
  }

  @DeleteMapping("/tokens/{id}")
  void deleteToken(Viewer viewer, @PathVariable long id) {
    accounts.deleteToken(viewer.requireSession(), id);
  }

  private Account open(Account account, HttpServletRequest request, HttpServletResponse response) {
    response.addHeader(HttpHeaders.SET_COOKIE, cookie(accounts.openSession(account), Duration.ofDays(Accounts.SESSION_DAYS), request));
    return account;
  }

  private static String cookie(String value, Duration age, HttpServletRequest request) {
    return ResponseCookie.from(COOKIE, value).path("/").maxAge(age).httpOnly(true).sameSite("Lax").secure(request.isSecure()).build().toString();
  }

  private static String given(String value) {
    if (value == null) throw ApiException.invalid("Il manque un champ.");
    return value;
  }

  private synchronized void limitAttempts(String address) {
    long now = System.currentTimeMillis() / 60_000;
    if (now != minute) {
      minute = now;
      attempts.clear();
    }
    if (attempts.merge(address, 1, Integer::sum) > limit) throw new ApiException(429, "TOO_MANY", "Trop de tentatives. Attendez une minute, puis réessayez.");
  }
}
