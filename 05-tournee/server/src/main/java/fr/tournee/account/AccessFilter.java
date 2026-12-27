package fr.tournee.account;

import fr.tournee.ApiException;
import io.vertx.core.http.HttpServerRequest;
import jakarta.ws.rs.container.ContainerRequestContext;
import java.net.URI;
import org.jboss.resteasy.reactive.server.ServerRequestFilter;

/** Reconnaît la session et refuse les écritures déclenchées par un autre site. */
class AccessFilter {
  static final String COOKIE = "tournee_session";
  private final Sessions sessions;
  private final CurrentAccount account;

  AccessFilter(Sessions sessions, CurrentAccount account) {
    this.sessions = sessions;
    this.account = account;
  }

  @ServerRequestFilter
  void filter(ContainerRequestContext request, HttpServerRequest http) {
    if (!request.getMethod().equals("GET") && !request.getMethod().equals("HEAD") && isForeign(request, http)) {
      throw new ApiException(403, "CROSS_SITE", "Requête refusée : elle vient d'un autre site.");
    }
    var cookie = request.getCookies().get(COOKIE);
    if (cookie != null) sessions.load(cookie.getValue(), account);
  }

  private static boolean isForeign(ContainerRequestContext request, HttpServerRequest http) {
    var site = request.getHeaderString("Sec-Fetch-Site");
    if (site != null) return !site.equals("same-origin") && !site.equals("none");
    // Navigateurs anciens : à défaut, comparer Origin à l'adresse demandée. Sans les deux, ce n'est pas un navigateur.
    var origin = request.getHeaderString("Origin");
    if (origin == null) return false;
    // authority() couvre l'en-tête Host de HTTP/1 et le pseudo-en-tête :authority de HTTP/2.
    var asked = http.authority();
    try {
      var from = URI.create(origin);
      return asked == null || !asked.host().equalsIgnoreCase(from.getHost()) || asked.port() != from.getPort();
    } catch (IllegalArgumentException e) {
      return true;
    }
  }
}
