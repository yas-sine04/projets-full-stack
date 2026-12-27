package fr.loupe.extract;

/** Sortes de documents. L'ordre est enregistré dans la base et dans l'index : ajouter seulement à la fin. */
public enum Type {
  OTHER("application/octet-stream"), PDF("application/pdf"), WORD("application/vnd.openxmlformats-officedocument.wordprocessingml.document"), OPEN_DOCUMENT("application/vnd.oasis.opendocument.text"), SLIDES("application/vnd.openxmlformats-officedocument.presentationml.presentation"), HTML("text/html"), TEXT("text/plain");

  public final String media;

  Type(String media) {
    this.media = media;
  }
}
