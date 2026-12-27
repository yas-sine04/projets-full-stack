package fr.guichet;

/** Refus dont le message est affiché tel quel à l'utilisateur. */
public class UserError extends RuntimeException {
  public UserError(String message) {
    super(message);
  }
}
