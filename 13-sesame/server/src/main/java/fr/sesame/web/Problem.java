package fr.sesame.web;

import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.ExceptionMapper;
import java.util.Map;
import org.slf4j.LoggerFactory;

/** Refus adressé à la page web. */
public final class Problem extends RuntimeException {
  final int status;
  final String code;

  public Problem(int status, String code, String message) {
    super(message, null, false, false);
    this.status = status;
    this.code = code;
  }

  public static Problem invalid(String message) { return new Problem(422, "INVALID", message); }
  public static Problem missing(String message) { return new Problem(404, "NOT_FOUND", message); }

  /** Refus adressé à une application, dans la forme prévue par OAuth. */
  public static final class OAuth extends RuntimeException {
    final int status;
    final String error;

    public OAuth(int status, String error, String message) {
      super(message, null, false, false);
      this.status = status;
      this.error = error;
    }
  }

  public static final class OAuthMapper implements ExceptionMapper<OAuth> {
    @Override
    public Response toResponse(OAuth e) {
      var response = Response.status(e.status).type(MediaType.APPLICATION_JSON_TYPE).entity(Map.of("error", e.error, "error_description", e.getMessage()));
      if (e.status == 401) response.header("WWW-Authenticate", "invalid_token".equals(e.error) ? "Bearer error=\"invalid_token\"" : "Basic realm=\"sesame\"");
      return response.build();
    }
  }

  public static final class Mapper implements ExceptionMapper<Throwable> {
    @Override
    public Response toResponse(Throwable e) {
      if (e instanceof Problem p) return answer(p.status, p.code, p.getMessage());
      if (e instanceof WebApplicationException w) {
        int status = w.getResponse().getStatus();
        if (status < 500) return answer(status, "REFUSED", switch (status) { case 404 -> "Adresse introuvable."; case 405 -> "Méthode refusée."; case 415 -> "Format refusé."; default -> "Demande invalide."; });
      }
      if (e instanceof com.fasterxml.jackson.core.JacksonException) return answer(400, "REFUSED", "Demande invalide.");
      LoggerFactory.getLogger(Problem.class).error("Erreur inattendue", e);
      return answer(500, "INTERNAL", "Le serveur a rencontré un problème.");
    }

    private static Response answer(int status, String code, String message) {
      return Response.status(status).type(MediaType.APPLICATION_JSON_TYPE).entity(Map.of("code", code, "message", message)).build();
    }
  }
}
