package fr.carreau.engine;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** Fonctions disponibles dans les formules. */
final class Function {
  private interface Body {
    Value apply(Evaluator e, List<Expr> a);
  }

  private static final Map<String, Function> ALL = new TreeMap<>();
  private static final int MANY = 50;

  static {
    // Sommes et comptages
    define("SOMME", 1, MANY, (e, a) -> e.number(e.numbers(a).stream().reduce(BigDecimal.ZERO, (x, y) -> x.add(y, Numbers.PRECISION))));
    define("MOYENNE", 1, MANY, (e, a) -> average(e, e.numbers(a)));
    define("MIN", 1, MANY, (e, a) -> e.number(e.numbers(a).stream().reduce(BigDecimal::min).orElse(BigDecimal.ZERO)));
    define("MAX", 1, MANY, (e, a) -> e.number(e.numbers(a).stream().reduce(BigDecimal::max).orElse(BigDecimal.ZERO)));
    define("NB", 1, MANY, (e, a) -> count(e.values(a).stream().filter(Value.Num.class::isInstance).count()));
    define("NBVAL", 1, MANY, (e, a) -> count(e.values(a).stream().filter(v -> !(v instanceof Value.Blank)).count()));
    define("NB.SI", 2, 2, (e, a) -> {
      var test = Criterion.of(e.scalar(a.get(1)));
      return count(e.cells(a.get(0)).stream().filter(test).count());
    });
    define("SOMME.SI", 2, 3, (e, a) -> e.number(matching(e, a).stream().reduce(BigDecimal.ZERO, (x, y) -> x.add(y, Numbers.PRECISION))));
    define("MOYENNE.SI", 2, 3, (e, a) -> average(e, matching(e, a)));
    // Logique. SI et SIERREUR n'évaluent que la branche utile.
    define("SI", 2, 3, (e, a) -> e.truth(a.get(0)) ? e.eval(a.get(1)) : a.size() > 2 ? e.eval(a.get(2)) : new Value.Bool(false));
    define("SIERREUR", 2, 2, (e, a) -> {
      try {
        var value = e.eval(a.get(0));
        if (!(value instanceof Value.Err)) return value;
      } catch (Evaluator.Failure f) {
        // remplacé ci-dessous
      }
      return e.eval(a.get(1));
    });
    define("ET", 1, MANY, (e, a) -> new Value.Bool(a.stream().allMatch(e::truth)));
    define("OU", 1, MANY, (e, a) -> new Value.Bool(a.stream().anyMatch(e::truth)));
    define("NON", 1, 1, (e, a) -> new Value.Bool(!e.truth(a.get(0))));
    define("ESTVIDE", 1, 1, (e, a) -> new Value.Bool(e.scalar(a.get(0)) instanceof Value.Blank));
    // Calcul
    define("ABS", 1, 1, (e, a) -> e.number(e.num(a.get(0)).abs()));
    define("ARRONDI", 1, 2, (e, a) -> round(e, a, RoundingMode.HALF_UP));
    define("ARRONDI.SUP", 1, 2, (e, a) -> round(e, a, RoundingMode.UP));
    define("ARRONDI.INF", 1, 2, (e, a) -> round(e, a, RoundingMode.DOWN));
    define("ENT", 1, 1, (e, a) -> e.number(e.num(a.get(0)).setScale(0, RoundingMode.FLOOR)));
    define("MOD", 2, 2, (e, a) -> modulo(e, e.num(a.get(0)), e.num(a.get(1))));
    define("RACINE", 1, 1, (e, a) -> {
      var x = e.num(a.get(0));
      if (x.signum() < 0) throw new Evaluator.Failure(Value.Err.NUM);
      return e.number(x.sqrt(Numbers.PRECISION));
    });
    // Texte
    define("CONCAT", 1, MANY, (e, a) -> {
      var text = new StringBuilder();
      for (var value : e.values(a)) {
        text.append(Evaluator.text(value));
        if (text.length() > Evaluator.MAX_TEXT) throw new Evaluator.Failure(Value.Err.VALUE);
      }
      return new Value.Text(text.toString());
    });
    define("NBCAR", 1, 1, (e, a) -> count(e.string(a.get(0)).length()));
    define("MAJUSCULE", 1, 1, (e, a) -> new Value.Text(e.string(a.get(0)).toUpperCase(Locale.FRENCH)));
    define("MINUSCULE", 1, 1, (e, a) -> new Value.Text(e.string(a.get(0)).toLowerCase(Locale.FRENCH)));
    define("SUPPRESPACE", 1, 1, (e, a) -> new Value.Text(e.string(a.get(0)).strip().replaceAll(" +", " ")));
    define("GAUCHE", 1, 2, (e, a) -> {
      var s = e.string(a.get(0));
      return new Value.Text(s.substring(0, Math.min(s.length(), length(e, a, 1))));
    });
    define("DROITE", 1, 2, (e, a) -> {
      var s = e.string(a.get(0));
      return new Value.Text(s.substring(s.length() - Math.min(s.length(), length(e, a, 1))));
    });
    // Recherche exacte dans la première colonne d'une plage.
    define("RECHERCHEV", 3, 3, (e, a) -> {
      var wanted = e.scalar(a.get(0));
      var area = e.area(a.get(1));
      int column = e.integer(a.get(2));
      if (column < 1) throw new Evaluator.Failure(Value.Err.VALUE);
      if (column > area.cols()) throw new Evaluator.Failure(Value.Err.REF);
      for (int row = area.top(); row <= area.bottom(); row++) {
        var candidate = e.at(row, area.left());
        if (candidate instanceof Value.Err || candidate instanceof Value.Blank) continue;
        if (Evaluator.compare(candidate, wanted) == 0) return e.check(e.at(row, area.left() + column - 1));
      }
      throw new Evaluator.Failure(Value.Err.NA);
    });
  }

  private final String name;
  private final int min;
  private final int max;
  private final Body body;

  private Function(String name, int min, int max, Body body) {
    this.name = name;
    this.min = min;
    this.max = max;
    this.body = body;
  }

  private static void define(String name, int min, int max, Body body) {
    ALL.put(name, new Function(name, min, max, body));
  }

  static Function named(String name) {
    return ALL.get(name);
  }

  static List<String> names() {
    return List.copyOf(ALL.keySet());
  }

  int min() {
    return min;
  }

  int max() {
    return max;
  }

  Value apply(Evaluator evaluator, List<Expr> arguments) {
    return body.apply(evaluator, arguments);
  }

  @Override
  public String toString() {
    return name;
  }

  private static Value count(long n) {
    return new Value.Num(BigDecimal.valueOf(n));
  }

  private static Value average(Evaluator e, List<BigDecimal> numbers) {
    if (numbers.isEmpty()) throw new Evaluator.Failure(Value.Err.DIV0);
    return e.number(numbers.stream().reduce(BigDecimal.ZERO, (x, y) -> x.add(y, Numbers.PRECISION)).divide(BigDecimal.valueOf(numbers.size()), Numbers.PRECISION));
  }

  /** Nombres de la plage à additionner dont la cellule de même rang remplit la condition. */
  private static List<BigDecimal> matching(Evaluator e, List<Expr> a) {
    var tested = e.area(a.get(0));
    var summed = a.size() > 2 ? e.area(a.get(2)) : tested;
    if (tested.rows() != summed.rows() || tested.cols() != summed.cols()) throw new Evaluator.Failure(Value.Err.VALUE);
    var test = Criterion.of(e.scalar(a.get(1)));
    var numbers = new ArrayList<BigDecimal>();
    for (int r = 0; r < tested.rows(); r++) {
      for (int c = 0; c < tested.cols(); c++) {
        if (test.test(e.at(tested.top() + r, tested.left() + c)) && e.check(e.at(summed.top() + r, summed.left() + c)) instanceof Value.Num n) numbers.add(n.value());
      }
    }
    return numbers;
  }

  private static Value round(Evaluator e, List<Expr> a, RoundingMode mode) {
    int digits = a.size() > 1 ? e.integer(a.get(1)) : 0;
    if (Math.abs(digits) > 20) throw new Evaluator.Failure(Value.Err.NUM);
    return e.number(e.num(a.get(0)).setScale(digits, mode));
  }

  /** Le résultat prend le signe du diviseur, comme dans les tableurs : MOD(-1;3) vaut 2. */
  private static Value modulo(Evaluator e, BigDecimal n, BigDecimal d) {
    if (d.signum() == 0) throw new Evaluator.Failure(Value.Err.DIV0);
    if ((long) (n.precision() - n.scale()) - (d.precision() - d.scale()) > 30) throw new Evaluator.Failure(Value.Err.NUM);
    var rest = n.remainder(d);
    return e.number(rest.signum() != 0 && rest.signum() != d.signum() ? rest.add(d) : rest);
  }

  private static int length(Evaluator e, List<Expr> a, int index) {
    int n = a.size() > index ? e.integer(a.get(index)) : 1;
    if (n < 0) throw new Evaluator.Failure(Value.Err.VALUE);
    return n;
  }
}
