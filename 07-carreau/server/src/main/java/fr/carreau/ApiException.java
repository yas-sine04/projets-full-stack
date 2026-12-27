package fr.carreau;

/** Refus dont le message est affiché tel quel. */
public class ApiException extends RuntimeException {
  private final int status;
  private final String code;

  public ApiException(int status, String code, String message) {
    super(message, null, false, false);
    this.status = status;
    this.code = code;
  }

  public static ApiException invalid(String message) {
    return new ApiException(422, "INVALID", message);
  }

  public static ApiException notFound() {
    return new ApiException(404, "NOT_FOUND", "Ce classeur n'existe pas, ou vous n'y avez plus accès.");
  }

  public int status() {
    return status;
  }

  public String code() {
    return code;
  }
}
