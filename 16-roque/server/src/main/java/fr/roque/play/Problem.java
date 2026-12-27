package fr.roque.play;

/** Un refus expliqué à la personne. */
public final class Problem extends RuntimeException {
  private static final long serialVersionUID = 1;
  public final int status;
  public final String code;
  public Problem(int status, String code, String message) { super(message); this.status = status; this.code = code; }
  public static Problem bad(String message) { return new Problem(400, "INVALID", message); }
  public static Problem missing(String message) { return new Problem(404, "MISSING", message); }
  public static Problem late(String message) { return new Problem(409, "LATE", message); }
}
