package fr.enclume.web;

import fr.enclume.ApiException;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice
class ApiErrors {
  private static final Logger LOG = LoggerFactory.getLogger(ApiErrors.class);

  record Body(String code, String message) {}

  @ExceptionHandler
  ResponseEntity<Body> expected(ApiException e) {
    return ResponseEntity.status(e.status()).body(new Body(e.code(), e.getMessage()));
  }

  @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
  ResponseEntity<Body> unreadable(Exception e) {
    return ResponseEntity.badRequest().body(new Body("INVALID", "Requête invalide."));
  }

  /** La personne est partie avant la fin de la réponse. */
  @ExceptionHandler(AsyncRequestNotUsableException.class)
  void gone() {}

  @ExceptionHandler
  ResponseEntity<Body> other(Exception e) throws IOException {
    if (e instanceof ErrorResponse known && known.getStatusCode().is4xxClientError()) {
      boolean missing = known.getStatusCode().value() == 404;
      return ResponseEntity.status(known.getStatusCode()).body(new Body(missing ? "NOT_FOUND" : "INVALID", missing ? "Page introuvable." : "Requête invalide."));
    }
    LOG.error("Erreur inattendue", e);
    return ResponseEntity.status(500).body(new Body("INTERNAL", "Le serveur a rencontré un problème."));
  }
}
