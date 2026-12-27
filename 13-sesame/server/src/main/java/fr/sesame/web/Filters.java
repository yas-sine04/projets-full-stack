package fr.sesame.web;

import fr.sesame.Core;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.container.ContainerResponseContext;
import jakarta.ws.rs.container.ContainerResponseFilter;
import jakarta.ws.rs.container.PreMatching;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.Set;

@PreMatching
public final class Filters implements ContainerRequestFilter, ContainerResponseFilter {
  private static final String POLICY = "default-src 'none'; script-src 'self'; style-src 'self'; font-src 'self'; img-src 'self' data:; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'";
  /** Appelables depuis le JavaScript d'une autre origine : aucune ne regarde le cookie. */
  private static final Set<String> OPEN = Set.of("oauth/token", "oauth/userinfo", "oauth/keys", "oauth/revoke", "oauth/device", ".well-known/openid-configuration", ".well-known/oauth-authorization-server");
  private final Core core;

  public Filters(Core core) { this.core = core; }

  @Override
  public void filter(ContainerRequestContext in) {
    String path = in.getUriInfo().getPath();
    if (in.getMethod().equals("OPTIONS") && OPEN.contains(path)) { in.abortWith(Response.noContent().build()); return; }
    if (!path.startsWith("api/") || in.getMethod().equals("GET") || in.getMethod().equals("HEAD")) return;
    // La console n'accepte que ses propres pages. Le type JSON écarte en plus les formulaires d'un autre site.
    String origin = in.getHeaderString("Origin"), site = in.getHeaderString("Sec-Fetch-Site");
    if (origin != null && !origin.equals(core.address().toString()) || site != null && !site.equals("same-origin")) throw new Problem(403, "ORIGIN", "Demande venue d'un autre site.");
    if (!MediaType.APPLICATION_JSON_TYPE.isCompatible(in.getMediaType() == null ? MediaType.TEXT_PLAIN_TYPE : in.getMediaType())) throw new Problem(415, "REFUSED", "Format refusé.");
  }

  @Override
  public void filter(ContainerRequestContext in, ContainerResponseContext out) {
    var h = out.getHeaders();
    h.putSingle("Content-Security-Policy", POLICY);
    h.putSingle("X-Content-Type-Options", "nosniff");
    // Les adresses portent des codes et des demandes : elles ne doivent pas fuir vers le site suivant.
    h.putSingle("Referrer-Policy", "no-referrer");
    h.putSingle("Cross-Origin-Opener-Policy", "same-origin");
    if (core.secure()) h.putSingle("Strict-Transport-Security", "max-age=31536000");
    if (!h.containsKey("Cache-Control")) h.putSingle("Cache-Control", "no-store");
    if (OPEN.contains(in.getUriInfo().getPath())) {
      h.putSingle("Access-Control-Allow-Origin", "*");
      h.putSingle("Access-Control-Allow-Headers", "Authorization, Content-Type");
      h.putSingle("Access-Control-Allow-Methods", "GET, POST");
    }
  }
}
