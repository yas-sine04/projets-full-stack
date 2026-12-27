package fr.folio.web;

import fr.folio.core.ApiException;
import io.micronaut.core.convert.exceptions.ConversionErrorException;
import io.micronaut.core.io.ResourceResolver;
import io.micronaut.http.HttpMethod;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Error;
import io.micronaut.http.exceptions.ContentLengthExceededException;
import io.micronaut.json.JsonSyntaxException;
import io.micronaut.web.router.exceptions.UnsatisfiedRouteException;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Toute erreur devient un message lisible, sans détail interne. */
@Controller
class Errors {
  private static final Logger LOG = LoggerFactory.getLogger(Errors.class);

  private final ResourceResolver resources;

  Errors(ResourceResolver resources) {
    this.resources = resources;
  }

  private static HttpResponse<?> answer(int status, String code, String message) {
    return HttpResponse.status(status, message.isEmpty() ? "" : "Refused").contentType(MediaType.APPLICATION_JSON_TYPE).body(Map.of("code", code, "message", message));
  }

  @Error(global = true)
  HttpResponse<?> refused(ApiException e) {
    return answer(e.status(), e.code(), e.getMessage());
  }

  @Error(global = true)
  HttpResponse<?> unreadable(ConversionErrorException e) {
    return answer(400, "BAD_REQUEST", "Requête illisible.");
  }

  @Error(global = true)
  HttpResponse<?> unreadable(JsonSyntaxException e) {
    return answer(400, "BAD_REQUEST", "Requête illisible.");
  }

  @Error(global = true)
  HttpResponse<?> incomplete(UnsatisfiedRouteException e) {
    return answer(400, "BAD_REQUEST", "Il manque une information.");
  }

  @Error(global = true)
  HttpResponse<?> tooLarge(ContentLengthExceededException e) {
    return answer(413, "TOO_LARGE", "Envoi trop volumineux.");
  }

  @Error(global = true)
  HttpResponse<?> unexpected(HttpRequest<?> request, Throwable e) {
    LOG.error("{} {}", request.getMethod(), request.getPath(), e);
    return answer(500, "INTERNAL", "Le serveur a rencontré un problème.");
  }

  /** Toute adresse inconnue hors de l'API est une page de l'application. */
  @Error(global = true, status = HttpStatus.NOT_FOUND)
  HttpResponse<?> unknown(HttpRequest<?> request) {
    if (request.getPath().startsWith("/api") || request.getPath().startsWith("/assets/") || request.getMethod() != HttpMethod.GET) return answer(404, "NOT_FOUND", "Adresse inconnue.");
    return resources.getResource("classpath:public/index.html").<HttpResponse<?>>map(page -> HttpResponse.ok(new io.micronaut.http.server.types.files.StreamedFile(page)).contentType(MediaType.TEXT_HTML_TYPE)).orElseGet(() -> answer(404, "NOT_FOUND", "Interface absente."));
  }
}
