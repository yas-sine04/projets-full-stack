package fr.carreau.engine;

import java.util.List;

/** Formule analysée. */
sealed interface Expr {
  record Constant(Value value) implements Expr {}

  record Cell(Ref ref) implements Expr {}

  record Range(Area area) implements Expr {}

  record Negate(Expr operand) implements Expr {}

  /** Signe plus : ne change rien, mais convertit en nombre. */
  record Plus(Expr operand) implements Expr {}

  record Percent(Expr operand) implements Expr {}

  record Binary(String operator, Expr left, Expr right) implements Expr {}

  record Call(Function function, List<Expr> arguments) implements Expr {}
}
