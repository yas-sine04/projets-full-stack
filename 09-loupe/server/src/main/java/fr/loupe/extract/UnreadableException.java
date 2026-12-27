package fr.loupe.extract;

/** Fichier qu'on ne sait pas lire. Le message est montré à la personne. */
public class UnreadableException extends Exception {
  public UnreadableException(String message) {
    super(message, null, false, false);
  }
}
