package fr.sesame.web;

import fr.sesame.Core;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;

/** L'interface, compilée dans le jar. Toute adresse inconnue rend la page unique, qui s'y retrouve. */
@Path("/")
public final class PagesResource {
  private static final Map<String, String> TYPES = Map.of("js", "text/javascript", "css", "text/css", "svg", "image/svg+xml", "woff2", "font/woff2", "html", "text/html; charset=utf-8");
  private final Core core;

  public PagesResource(Core core) { this.core = core; }

  @GET @Path("health")
  public Map<String, String> health() {
    core.db().useHandle(h -> h.execute("SELECT 1"));
    return Map.of("status", "UP");
  }

  @GET @Path("{path: (?!api/|oauth/|\\.well-known/).*}")
  public Response page(@PathParam("path") String path) throws IOException {
    String extension = path.substring(path.lastIndexOf('.') + 1);
    if (!path.contains("..") && TYPES.containsKey(extension)) {
      byte[] found = read(path);
      if (found == null) throw Problem.missing("Fichier introuvable.");
      // Le nom des fichiers compilés change avec leur contenu.
      return Response.ok(found, TYPES.get(extension)).header("Cache-Control", path.startsWith("assets/") ? "public, max-age=31536000, immutable" : "no-cache").build();
    }
    return Response.ok(read("index.html"), TYPES.get("html")).header("Cache-Control", "no-cache").build();
  }

  private static byte[] read(String path) throws IOException {
    try (InputStream in = PagesResource.class.getResourceAsStream("/public/" + path)) { return in == null ? null : in.readAllBytes(); }
  }
}
