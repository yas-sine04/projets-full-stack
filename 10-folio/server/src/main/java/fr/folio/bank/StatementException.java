package fr.folio.bank;

/** Relevé illisible. Le message est montré à la personne. */
public class StatementException extends Exception {
  public StatementException(String message) {
    super(message, null, false, false);
  }
}
