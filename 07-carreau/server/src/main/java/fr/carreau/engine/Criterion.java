package fr.carreau.engine;

import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;

/** Condition de NB.SI et SOMME.SI : « >=10 », « <>payé », « pom* », ou une valeur à égaler. */
final class Criterion {
  private static final int MAX_PATTERN = 255;

  private Criterion() {}

  static Predicate<Value> of(Value criterion) {
    if (!(criterion instanceof Value.Text text)) return v -> !(v instanceof Value.Err) && v.getClass() == criterion.getClass() && Evaluator.compare(v, criterion) == 0;
    var operator = List.of("<=", ">=", "<>", "<", ">", "=").stream().filter(text.value()::startsWith).findFirst().orElse("");
    var operand = text.value().substring(operator.length());
    if (operand.length() > MAX_PATTERN) throw new Evaluator.Failure(Value.Err.VALUE);
    var number = Numbers.parse(operand);
    if (number.isPresent()) {
      var wanted = new Value.Num(number.get());
      return v -> v instanceof Value.Num ? accepts(operator, Evaluator.compare(v, wanted)) : operator.equals("<>");
    }
    if (operator.isEmpty() || operator.equals("=") || operator.equals("<>")) {
      var pattern = operand.toLowerCase(Locale.FRENCH);
      Predicate<Value> matches = v -> operand.isEmpty() ? v instanceof Value.Blank : v instanceof Value.Text t && glob(pattern, t.value().toLowerCase(Locale.FRENCH));
      return operator.equals("<>") ? matches.negate() : matches;
    }
    return v -> v instanceof Value.Text && accepts(operator, Evaluator.compare(v, new Value.Text(operand)));
  }

  private static boolean accepts(String operator, int comparison) {
    return switch (operator) {
      case "<" -> comparison < 0;
      case "<=" -> comparison <= 0;
      case ">" -> comparison > 0;
      case ">=" -> comparison >= 0;
      case "<>" -> comparison != 0;
      default -> comparison == 0;
    };
  }

  /** « * » remplace n'importe quelle suite, « ? » un caractère. Sans expression régulière, donc sans explosion de durée. */
  static boolean glob(String pattern, String text) {
    int p = 0;
    int t = 0;
    int star = -1;
    int mark = 0;
    while (t < text.length()) {
      if (p < pattern.length() && pattern.charAt(p) == '*') {
        star = p++;
        mark = t;
      } else if (p < pattern.length() && (pattern.charAt(p) == '?' || pattern.charAt(p) == text.charAt(t))) {
        p++;
        t++;
      } else if (star >= 0) {
        p = star + 1;
        t = ++mark;
      } else {
        return false;
      }
    }
    while (p < pattern.length() && pattern.charAt(p) == '*') p++;
    return p == pattern.length();
  }
}
