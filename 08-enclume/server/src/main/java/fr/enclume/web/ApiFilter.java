package fr.enclume.web;

import fr.enclume.account.Accounts;
import fr.enclume.account.Viewer;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.WebUtils;

/** Reconnaît l'auteur de la requête, refuse les écritures venues d'un autre site et pose les en-têtes de sécurité. */
@Component
class ApiFilter extends OncePerRequestFilter {
  static final String VIEWER = "enclume.viewer";
  private static final Set<String> READS = Set.of("GET", "HEAD", "OPTIONS");
  private static final String CSP = "default-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; object-src 'none'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'";
  private final Accounts accounts;

  ApiFilter(Accounts accounts) {
    this.accounts = accounts;
  }

  @Override
  protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws ServletException, IOException {
    response.setHeader("X-Content-Type-Options", "nosniff");
    response.setHeader("Referrer-Policy", "same-origin");
    response.setHeader("Content-Security-Policy", CSP);
    var path = request.getRequestURI();
    if (path.startsWith("/api/")) {
      response.setHeader("Cache-Control", "no-store");
      // Les exécuteurs ont leurs propres jetons.
      if (!path.startsWith("/api/runner/")) {
        boolean write = !READS.contains(request.getMethod());
        var header = request.getHeader("Authorization");
        var viewer = Viewer.ANONYMOUS;
        if (header != null && header.startsWith("Bearer ")) {
          var found = accounts.byToken(header.substring(7).strip());
          if (found.isEmpty()) {
            refuse(response, 401, "BAD_TOKEN", "Jeton inconnu ou supprimé.");
            return;
          }
          viewer = found.get();
          if (write && !viewer.canWrite()) {
            refuse(response, 403, "READ_ONLY_TOKEN", "Ce jeton permet seulement de lire.");
            return;
          }
        } else {
          if (write && foreign(request)) {
            refuse(response, 403, "CROSS_SITE", "Requête refusée : elle vient d'un autre site.");
            return;
          }
          var cookie = WebUtils.getCookie(request, "enclume_session");
          if (cookie != null) viewer = accounts.bySession(cookie.getValue()).map(a -> new Viewer(a, false, true)).orElse(viewer);
        }
        request.setAttribute(VIEWER, viewer);
      }
    }
    chain.doFilter(request, response);
  }

  private static boolean foreign(HttpServletRequest request) {
    var site = request.getHeader("Sec-Fetch-Site");
    if (site != null) return !site.equals("same-origin") && !site.equals("none");
    var origin = request.getHeader("Origin");
    if (origin == null) return false;
    try {
      return !request.getHeader("Host").equals(URI.create(origin).getAuthority());
    } catch (IllegalArgumentException e) {
      return true;
    }
  }

  static void refuse(HttpServletResponse response, int status, String code, String message) throws IOException {
    response.setStatus(status);
    response.setContentType("application/json;charset=UTF-8");
    response.getWriter().write("{\"code\":\"%s\",\"message\":\"%s\"}".formatted(code, message));
  }
}
