package fr.loupe;

import io.helidon.http.HeaderNames;
import io.helidon.webserver.http.Handler;
import io.helidon.webserver.http.ServerRequest;
import io.helidon.webserver.http.ServerResponse;
import java.io.IOException;
import java.util.Map;

/** Interface compilée, rangée dans le programme. Toute adresse inconnue est une page de l'application. */
final class Pages implements Handler {
  private static final Map<String, String> MEDIA = Map.of("html", "text/html; charset=utf-8", "js", "text/javascript; charset=utf-8", "css", "text/css; charset=utf-8", "svg", "image/svg+xml", "woff2", "font/woff2");

  @Override
  public void handle(ServerRequest request, ServerResponse response) throws IOException {
    var path = request.path().path();
    // Les fichiers d'« assets » ont une empreinte dans leur nom : ils ne changent jamais.
    boolean asset = path.matches("/assets/[\\w.-]+");
    var file = asset || path.matches("/[\\w-]+\\.svg") ? path : "/index.html";
    try (var in = Pages.class.getResourceAsStream("/public" + file)) {
      if (in == null) throw new ApiException(404, "NOT_FOUND", "Page introuvable.");
      response.header(HeaderNames.CONTENT_TYPE, MEDIA.getOrDefault(file.substring(file.lastIndexOf('.') + 1), "application/octet-stream"))
          .header(HeaderNames.CACHE_CONTROL, asset ? "public, max-age=31536000, immutable" : "no-cache").send(in.readAllBytes());
    }
  }
}
