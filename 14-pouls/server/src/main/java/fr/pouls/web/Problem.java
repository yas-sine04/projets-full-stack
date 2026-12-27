package fr.pouls.web;

/** Un refus, avec un message fait pour être lu. */
public final class Problem extends RuntimeException {
  public final int status;
  public final String code;
  public Problem(int status, String code, String message) { super(message, null, false, false); this.status = status; this.code = code; }
  static Problem invalid(String message) { return new Problem(400, "INVALID", message); }
  static Problem missing() { return new Problem(404, "NOT_FOUND", "Introuvable : supprimé entre-temps ?"); }
}
