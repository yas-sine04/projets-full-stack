package fr.comptoir.web;

import org.springframework.http.HttpStatus;

/** Erreur métier : son message est destiné à l'utilisateur. */
public class ApiException extends RuntimeException {
  private final HttpStatus status;
  private final String code;
  private final transient Object details;

  public ApiException(HttpStatus status, String code, String message, Object details) {
    super(message);
    this.status = status;
    this.code = code;
    this.details = details;
  }

  public ApiException(HttpStatus status, String code, String message) {
    this(status, code, message, null);
  }

  public static ApiException notFound(String what) {
    return new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", what + " introuvable.");
  }

  public static ApiException conflict(String code, String message) {
    return new ApiException(HttpStatus.CONFLICT, code, message);
  }

  public HttpStatus status() {
    return status;
  }

  public String code() {
    return code;
  }

  public Object details() {
    return details;
  }
}
