package fr.comptoir.web;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

/** Traduit toute erreur en un même format JSON : code, message, détails. */
@RestControllerAdvice
class ApiErrors {
  private static final Logger log = LoggerFactory.getLogger(ApiErrors.class);

  record Body(String code, String message, Object details) {}

  @ExceptionHandler
  ResponseEntity<Body> business(ApiException e) {
    return ResponseEntity.status(e.status()).body(new Body(e.code(), e.getMessage(), e.details()));
  }

  @ExceptionHandler
  ResponseEntity<Body> invalid(MethodArgumentNotValidException e) {
    var error = e.getBindingResult().getFieldErrors().stream().findFirst();
    var message = error.map(f -> f.getDefaultMessage()).orElse("Requête invalide.");
    return ResponseEntity.badRequest().body(new Body("INVALID_INPUT", message, error.map(f -> f.getField()).orElse(null)));
  }

  @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
  ResponseEntity<Body> unreadable(Exception e) {
    return ResponseEntity.badRequest().body(new Body("BAD_REQUEST", "Requête invalide.", null));
  }

  @ExceptionHandler
  ResponseEntity<Body> other(Exception e) {
    if (e instanceof ErrorResponse known && known.getStatusCode().is4xxClientError()) {
      var missing = known.getStatusCode().value() == 404;
      return ResponseEntity.status(known.getStatusCode())
          .body(new Body(missing ? "NOT_FOUND" : "BAD_REQUEST", missing ? "Ressource introuvable." : "Requête invalide.", null));
    }
    log.error("Erreur inattendue", e);
    return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
        .body(new Body("INTERNAL", "Une erreur inattendue est survenue.", null));
  }
}
