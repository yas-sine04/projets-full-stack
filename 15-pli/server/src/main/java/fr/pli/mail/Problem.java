package fr.pli.mail;

/** Une demande qui ne peut pas aboutir, avec de quoi l'expliquer. */
public final class Problem extends RuntimeException {
  private static final long serialVersionUID = 1;
  public final int status;
  public final String code;
  public Problem(int status, String code, String message) { super(message, null, false, false); this.status = status; this.code = code; }
  public static Problem bad(String message) { return new Problem(400, "BAD", message); }
  public static Problem missing(String message) { return new Problem(404, "MISSING", message); }
}
