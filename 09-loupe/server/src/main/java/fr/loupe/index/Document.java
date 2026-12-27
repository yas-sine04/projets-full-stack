package fr.loupe.index;

/** Ce que l'index retient d'un document. day est un nombre de jours depuis 1970, ou NO_DAY. */
public record Document(long id, long collection, int type, int day, String title, String body) {
  public static final int NO_DAY = Integer.MIN_VALUE;
}
