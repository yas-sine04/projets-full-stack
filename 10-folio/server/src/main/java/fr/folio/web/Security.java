package fr.folio.web;

import fr.folio.core.ApiException;
import fr.folio.store.Accounts;
import io.micronaut.core.annotation.Order;
import io.micronaut.http.HttpMethod;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.MutableHttpResponse;
import io.micronaut.http.annotation.RequestFilter;
import io.micronaut.http.annotation.ResponseFilter;
import io.micronaut.http.annotation.ServerFilter;
import io.micronaut.scheduling.TaskExecutors;
import io.micronaut.scheduling.annotation.ExecuteOn;
import java.net.URI;

/** Vérifie d'où vient chaque requête et qui la fait. */
@ServerFilter(ServerFilter.MATCH_ALL_PATTERN)
class Security {
  static final String COOKIE = "folio_session";
  static final String USER = "folio.user";
  private static final String CSP = "default-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; frame-ancestors 'none'; base-uri 'none'; form-action 'self'";

  private final Accounts accounts;

  Security(Accounts accounts) {
    this.accounts = accounts;
  }

  @RequestFilter("/api/**")
  @Order(1)
  @ExecuteOn(TaskExecutors.BLOCKING)
  void check(HttpRequest<?> request) {
    if (request.getMethod() != HttpMethod.GET && request.getMethod() != HttpMethod.HEAD && foreign(request)) throw new ApiException(403, "CROSS_SITE", "Requête refusée : elle vient d'un autre site.");
    accounts.bySession(token(request)).ifPresent(a -> request.setAttribute(USER, a));
  }

  @ResponseFilter
  void protect(HttpRequest<?> request, MutableHttpResponse<?> response) {
    response.header("Content-Security-Policy", CSP).header("X-Content-Type-Options", "nosniff").header("Referrer-Policy", "same-origin");
    // Les fichiers d'« assets » ont une empreinte dans leur nom : ils ne changent jamais.
    var path = request.getPath();
    response.getHeaders().set("Cache-Control", path.startsWith("/api") ? "no-store" : path.startsWith("/assets/") && response.code() == 200 ? "public, max-age=31536000, immutable" : "no-cache");
  }

  static String token(HttpRequest<?> request) {
    return request.getCookies().findCookie(COOKIE).map(c -> c.getValue()).orElse(null);
  }

  /** Vrai si la requête est déclenchée par un autre site. Le navigateur, lui, ne ment pas sur ces en-têtes. */
  private static boolean foreign(HttpRequest<?> request) {
    var site = request.getHeaders().get("Sec-Fetch-Site");
    if (site != null) return !site.equals("same-origin") && !site.equals("none");
    var origin = request.getHeaders().get("Origin");
    if (origin == null) return false;
    try {
      return !String.valueOf(request.getHeaders().get("Host")).equalsIgnoreCase(URI.create(origin).getRawAuthority());
    } catch (IllegalArgumentException e) {
      return true;
    }
  }
}
