package fr.quai.gtfs;

/** Fichier inutilisable. Le message est montré à la personne. */
public class GtfsException extends RuntimeException {
  public GtfsException(String message) {
    super(message, null, false, false);
  }
}
