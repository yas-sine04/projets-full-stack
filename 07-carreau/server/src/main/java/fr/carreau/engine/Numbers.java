package fr.carreau.engine;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.Optional;
import java.util.regex.Pattern;

/** Nombres à l'usage français : virgule décimale, espaces entre les milliers, pourcentages. */
final class Numbers {
  /** Seize chiffres significatifs en décimal : 0,1 + 0,2 vaut exactement 0,3. */
  static final MathContext PRECISION = MathContext.DECIMAL64;
  private static final int MAX_EXPONENT = 300;
  private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
  /** Un groupe de milliers contient toujours trois chiffres : « 1 2 » n'est pas un nombre. */
  private static final Pattern NUMBER = Pattern.compile("[+-]?(\\d{1,3}([ \\u00a0\\u202f]\\d{3})+|\\d+)?(,\\d+)?([eE][+-]?\\d{1,3})?([ \\u00a0\\u202f]?%)?");

  private Numbers() {}

  static Optional<BigDecimal> parse(String text) {
    var t = text.strip();
    if (t.length() > 60 || !NUMBER.matcher(t).matches() || t.chars().noneMatch(Character::isDigit) || "eE".indexOf(t.replaceFirst("^[+-]", "").charAt(0)) >= 0) return Optional.empty();
    boolean percent = t.endsWith("%");
    var plain = t.replaceAll("[ \\u00a0\\u202f%]", "").replace(',', '.');
    var value = new BigDecimal(plain).round(PRECISION);
    return tame(percent ? value.divide(HUNDRED, PRECISION) : value);
  }

  /** Écarte les nombres démesurés, dont le calcul exact coûterait trop cher ; les infimes deviennent zéro. */
  static Optional<BigDecimal> tame(BigDecimal value) {
    if (value.signum() == 0) return Optional.of(BigDecimal.ZERO);
    int exponent = value.precision() - value.scale();
    if (exponent > MAX_EXPONENT) return Optional.empty();
    return Optional.of(exponent < -MAX_EXPONENT ? BigDecimal.ZERO : value);
  }

  static String format(BigDecimal value) {
    if (value.signum() == 0) return "0";
    int exponent = value.precision() - value.scale();
    if (exponent > 15 || exponent < -8) {
      var v = value.round(new MathContext(6)).stripTrailingZeros();
      var digits = v.unscaledValue().abs().toString();
      return (v.signum() < 0 ? "-" : "") + digits.charAt(0) + (digits.length() > 1 ? "," + digits.substring(1) : "") + "E" + (v.precision() - v.scale() - 1);
    }
    return value.setScale(Math.min(10, Math.max(0, value.scale())), RoundingMode.HALF_UP).stripTrailingZeros().toPlainString().replace('.', ',');
  }
}
