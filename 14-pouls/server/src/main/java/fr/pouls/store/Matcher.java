package fr.pouls.store;

import com.google.re2j.Pattern;

/** Une condition sur une étiquette. Les expressions régulières passent par RE2, dont la durée reste proportionnelle au texte. */
public record Matcher(String label, Op op, String value, Pattern pattern) {
  public enum Op {
    EQUAL("="), NOT_EQUAL("!="), REGEX("=~"), NOT_REGEX("!~");
    public final String sign;
    Op(String sign) { this.sign = sign; }
  }

  /** @throws com.google.re2j.PatternSyntaxException si l'expression est invalide */
  public static Matcher of(String label, Op op, String value) {
    return new Matcher(label, op, value, op == Op.REGEX || op == Op.NOT_REGEX ? Pattern.compile(value, Pattern.DOTALL) : null);
  }

  public boolean matches(String text) {
    return switch (op) {
      case EQUAL -> text.equals(value);
      case NOT_EQUAL -> !text.equals(value);
      case REGEX -> pattern.matches(text);
      case NOT_REGEX -> !pattern.matches(text);
    };
  }
  @Override public String toString() { return label + op.sign + '"' + value + '"'; }
}
