package fr.silo.core;

/** Demande refusée, avec le code et le statut HTTP que S3 emploie dans ce cas. */
public final class Refused extends RuntimeException {
  public final String code;
  public final int status;

  public Refused(int status, String code, String message) {
    super(message, null, false, false);
    this.code = code;
    this.status = status;
  }

  public static Refused noBucket() { return new Refused(404, "NoSuchBucket", "Ce compartiment n'existe pas."); }
  public static Refused noKey() { return new Refused(404, "NoSuchKey", "Cet objet n'existe pas."); }
  public static Refused noVersion() { return new Refused(404, "NoSuchVersion", "Cette version n'existe pas."); }
  public static Refused noUpload() { return new Refused(404, "NoSuchUpload", "Cet envoi n'existe pas, ou il est terminé."); }
  public static Refused argument(String message) { return new Refused(400, "InvalidArgument", message); }
  public static Refused request(String message) { return new Refused(400, "InvalidRequest", message); }
  public static Refused precondition() { return new Refused(412, "PreconditionFailed", "Une des conditions posées n'est pas remplie."); }
}
