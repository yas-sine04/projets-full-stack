package fr.carreau.engine;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.BiFunction;

/** Calcule une formule à partir des valeurs déjà connues des autres cellules. */
final class Evaluator {
  static final int MAX_TEXT = 10_000;

  /** Interrompt le calcul ; la cellule affiche l'erreur. Sans pile d'appels, car c'est un résultat ordinaire. */
  static final class Failure extends RuntimeException {
    private final Value.Err error;

    Failure(Value.Err error) {
      super(error.code(), null, false, false);
      this.error = error;
    }
  }

  private final BiFunction<Integer, Integer, Value> cells;

  Evaluator(BiFunction<Integer, Integer, Value> cells) {
    this.cells = cells;
  }

  /** Valeur d'une cellule. Une référence à une cellule vide vaut zéro, comme dans les tableurs. */
  Value result(Expr expr) {
    try {
      var value = scalar(expr);
      if (value instanceof Value.Blank) return new Value.Num(BigDecimal.ZERO);
      return value instanceof Value.Text t && t.value().length() > MAX_TEXT ? Value.Err.VALUE : value;
    } catch (Failure f) {
      return f.error;
    }
  }

  Value at(int row, int col) {
    return cells.apply(row, col);
  }

  Value eval(Expr expr) {
    return switch (expr) {
      case Expr.Constant c -> check(c.value());
      case Expr.Cell c -> check(at(c.ref().row(), c.ref().col()));
      case Expr.Range r -> throw new Failure(Value.Err.VALUE);
      case Expr.Negate n -> number(num(n.operand()).negate());
      case Expr.Plus p -> number(num(p.operand()));
      case Expr.Percent p -> chain(p);
      case Expr.Binary b -> chain(b);
      case Expr.Call c -> c.function().apply(this, c.arguments());
    };
  }

  Value scalar(Expr expr) {
    return check(eval(expr));
  }

  Value check(Value value) {
    if (value instanceof Value.Err e) throw new Failure(e);
    return value;
  }

  /** 1+1+1… s'emboîte par la gauche, sur toute la longueur de la formule : on remonte la chaîne sans récursion, qui épuiserait la pile. */
  private Value chain(Expr expr) {
    var pending = new ArrayDeque<Expr>();
    while (true) {
      if (expr instanceof Expr.Binary b) { pending.push(b); expr = b.left(); }
      else if (expr instanceof Expr.Percent p) { pending.push(p); expr = p.operand(); }
      else break;
    }
    var value = scalar(expr);
    for (var step : pending) value = check(step instanceof Expr.Binary b ? binary(b, value) : number(num(value).movePointLeft(2)));
    return value;
  }

  private Value binary(Expr.Binary b, Value left) {
    var right = scalar(b.right());
    return switch (b.operator()) {
      case "+" -> number(num(left).add(num(right), Numbers.PRECISION));
      case "-" -> number(num(left).subtract(num(right), Numbers.PRECISION));
      case "*" -> number(num(left).multiply(num(right), Numbers.PRECISION));
      case "/" -> {
        if (num(right).signum() == 0) throw new Failure(Value.Err.DIV0);
        yield number(num(left).divide(num(right), Numbers.PRECISION));
      }
      case "^" -> power(num(left), num(right));
      case "&" -> {
        var text = text(left) + text(right);
        if (text.length() > MAX_TEXT) throw new Failure(Value.Err.VALUE);
        yield new Value.Text(text);
      }
      case "=" -> new Value.Bool(compare(left, right) == 0);
      case "<>" -> new Value.Bool(compare(left, right) != 0);
      case "<" -> new Value.Bool(compare(left, right) < 0);
      case "<=" -> new Value.Bool(compare(left, right) <= 0);
      case ">" -> new Value.Bool(compare(left, right) > 0);
      case ">=" -> new Value.Bool(compare(left, right) >= 0);
      default -> throw new IllegalStateException(b.operator());
    };
  }

  private Value power(BigDecimal base, BigDecimal exponent) {
    if (base.signum() == 0) {
      if (exponent.signum() < 0) throw new Failure(Value.Err.DIV0);
      return number(exponent.signum() == 0 ? BigDecimal.ONE : BigDecimal.ZERO);
    }
    // Estimer la taille d'abord : un calcul exact démesuré n'est jamais lancé.
    double size = exponent.doubleValue() * Math.log10(base.abs().doubleValue());
    if (size > 300) throw new Failure(Value.Err.NUM);
    if (size < -300) return number(BigDecimal.ZERO);
    boolean whole = exponent.stripTrailingZeros().scale() <= 0;
    if (whole && exponent.abs().compareTo(BigDecimal.valueOf(999)) <= 0) {
      int n = exponent.intValueExact();
      var power = base.pow(Math.abs(n), new MathContext(34));
      return number(n < 0 ? BigDecimal.ONE.divide(power, Numbers.PRECISION) : power.round(Numbers.PRECISION));
    }
    if (base.signum() < 0 && !whole) throw new Failure(Value.Err.NUM);
    double magnitude = Math.pow(base.abs().doubleValue(), exponent.doubleValue());
    boolean odd = whole && exponent.toBigInteger().testBit(0) && !exponent.toBigInteger().equals(BigInteger.ZERO);
    return real(base.signum() < 0 && odd ? -magnitude : magnitude);
  }

  private Value real(double value) {
    if (Double.isNaN(value) || Double.isInfinite(value)) throw new Failure(Value.Err.NUM);
    return number(new BigDecimal(value, Numbers.PRECISION));
  }

  Value number(BigDecimal value) {
    return new Value.Num(Numbers.tame(value).orElseThrow(() -> new Failure(Value.Err.NUM)));
  }

  // Conversions

  BigDecimal num(Expr expr) {
    return num(scalar(expr));
  }

  static BigDecimal num(Value value) {
    return switch (value) {
      case Value.Num n -> n.value();
      case Value.Bool b -> b.value() ? BigDecimal.ONE : BigDecimal.ZERO;
      case Value.Blank blank -> BigDecimal.ZERO;
      case Value.Text t -> Numbers.parse(t.value()).orElseThrow(() -> new Failure(Value.Err.VALUE));
      case Value.Err e -> throw new Failure(e);
    };
  }

  int integer(Expr expr) {
    var value = num(expr);
    if (value.abs().compareTo(BigDecimal.valueOf(1_000_000)) > 0) throw new Failure(Value.Err.VALUE);
    return value.intValue();
  }

  boolean truth(Expr expr) {
    var value = scalar(expr);
    return switch (value) {
      case Value.Bool b -> b.value();
      case Value.Text t -> throw new Failure(Value.Err.VALUE);
      default -> num(value).signum() != 0;
    };
  }

  String string(Expr expr) {
    return text(scalar(expr));
  }

  static String text(Value value) {
    return switch (value) {
      case Value.Num n -> Numbers.format(n.value());
      case Value.Text t -> t.value();
      case Value.Bool b -> b.value() ? "VRAI" : "FAUX";
      case Value.Blank blank -> "";
      case Value.Err e -> e.code();
    };
  }

  /** Ordre des tableurs : nombres, puis textes sans distinction de casse, puis booléens. Une cellule vide s'adapte à l'autre côté. */
  static int compare(Value a, Value b) {
    if (a instanceof Value.Blank && !(b instanceof Value.Blank)) return compare(emptyLike(b), b);
    if (b instanceof Value.Blank && !(a instanceof Value.Blank)) return compare(a, emptyLike(a));
    if (a instanceof Value.Num x && b instanceof Value.Num y) return x.value().compareTo(y.value());
    if (a instanceof Value.Text x && b instanceof Value.Text y) return x.value().toLowerCase(Locale.FRENCH).compareTo(y.value().toLowerCase(Locale.FRENCH));
    if (a instanceof Value.Bool x && b instanceof Value.Bool y) return Boolean.compare(x.value(), y.value());
    return Integer.compare(rank(a), rank(b));
  }

  private static Value emptyLike(Value other) {
    return switch (other) {
      case Value.Text t -> new Value.Text("");
      case Value.Bool b -> new Value.Bool(false);
      default -> new Value.Num(BigDecimal.ZERO);
    };
  }

  private static int rank(Value value) {
    return switch (value) {
      case Value.Num n -> 0;
      case Value.Text t -> 1;
      case Value.Bool b -> 2;
      default -> 3;
    };
  }

  // Arguments en plages

  Area area(Expr expr) {
    return switch (expr) {
      case Expr.Range r -> r.area();
      case Expr.Cell c -> Area.of(c.ref(), c.ref());
      default -> throw new Failure(eval(expr) instanceof Value.Err e ? e : Value.Err.VALUE);
    };
  }

  /** Cellules d'une plage, vides et erreurs comprises. */
  List<Value> cells(Expr expr) {
    var area = area(expr);
    var values = new ArrayList<Value>(area.size());
    for (int row = area.top(); row <= area.bottom(); row++) {
      for (int col = area.left(); col <= area.right(); col++) values.add(at(row, col));
    }
    return values;
  }

  /** Toutes les valeurs des arguments, plages dépliées. Une erreur interrompt le calcul. */
  List<Value> values(List<Expr> arguments) {
    var values = new ArrayList<Value>();
    for (var argument : arguments) {
      if (argument instanceof Expr.Range || argument instanceof Expr.Cell) cells(argument).forEach(v -> values.add(check(v)));
      else values.add(scalar(argument));
    }
    return values;
  }

  /** Nombres des arguments. Dans une cellule, un texte est ignoré ; écrit dans la formule, il doit être un nombre. */
  List<BigDecimal> numbers(List<Expr> arguments) {
    var numbers = new ArrayList<BigDecimal>();
    for (var argument : arguments) {
      if (argument instanceof Expr.Range || argument instanceof Expr.Cell) {
        for (var value : cells(argument)) if (check(value) instanceof Value.Num n) numbers.add(n.value());
      } else {
        numbers.add(num(argument));
      }
    }
    return numbers;
  }
}
