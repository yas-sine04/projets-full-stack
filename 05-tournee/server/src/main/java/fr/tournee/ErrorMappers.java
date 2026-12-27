package fr.tournee;

import jakarta.validation.ConstraintViolationException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.Comparator;
import org.jboss.logging.Logger;
import org.jboss.resteasy.reactive.server.ServerExceptionMapper;
import tools.jackson.core.JacksonException;

/** Toute erreur devient un même objet JSON : code, message, champ concerné. */
class ErrorMappers {
  private static final Logger LOG = Logger.getLogger(ErrorMappers.class);

  record Body(String code, String message, String field) {}

  private static Response reply(int status, String code, String message, String field) {
    return Response.status(status).type(MediaType.APPLICATION_JSON).entity(new Body(code, message, field)).build();
  }

  @ServerExceptionMapper
  Response business(ApiException e) {
    return reply(e.status(), e.code(), e.getMessage(), null);
  }

  @ServerExceptionMapper
  Response invalid(ConstraintViolationException e) {
    var first = e.getConstraintViolations().stream().min(Comparator.comparing(v -> v.getPropertyPath().toString())).orElseThrow();
    // « create.content.stops[3].name » devient « stops[3].name ».
    var field = first.getPropertyPath().toString().replaceFirst("^[^.]*\\.[^.]*\\.?", "");
    return reply(400, "INVALID_INPUT", first.getMessage(), field);
  }

  @ServerExceptionMapper
  Response unreadable(JacksonException e) {
    return reply(400, "BAD_REQUEST", "Requête invalide.", null);
  }

  @ServerExceptionMapper
  Response http(WebApplicationException e) {
    int status = e.getResponse().getStatus();
    if (status >= 500) return other(e);
    if (status < 400) return e.getResponse();
    return status == 404 ? reply(404, "NOT_FOUND", "Ressource introuvable.", null) : reply(status, "BAD_REQUEST", "Requête invalide.", null);
  }

  @ServerExceptionMapper
  Response other(Throwable e) {
    LOG.error("Erreur inattendue", e);
    return reply(500, "INTERNAL", "Une erreur inattendue est survenue.", null);
  }
}
