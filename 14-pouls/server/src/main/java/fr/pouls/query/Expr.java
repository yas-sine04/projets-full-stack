package fr.pouls.query;

import fr.pouls.store.Matcher;
import java.util.List;

/** Une requête, une fois analysée. Les durées sont en millisecondes. */
public sealed interface Expr {
  enum Type {
    SCALAR("un nombre"), VECTOR("des séries"), RANGE("des séries sur une durée, comme x[5m]"), TEXT("un texte");
    final String words;
    Type(String words) { this.words = words; }
  }

  Type type();

  record Number(double value) implements Expr { public Type type() { return Type.SCALAR; } }
  record Text(String value) implements Expr { public Type type() { return Type.TEXT; } }
  /** range = 0 : la dernière valeur connue. */
  record Select(List<Matcher> matchers, long range, long offset) implements Expr { public Type type() { return range > 0 ? Type.RANGE : Type.VECTOR; } }
  record Subquery(Expr of, long range, long step, long offset) implements Expr { public Type type() { return Type.RANGE; } }
  record Negate(Expr of) implements Expr { public Type type() { return of.type(); } }
  record Binary(String op, Expr left, Expr right, boolean bool, Matching matching) implements Expr {
    public Type type() { return left.type() == Type.SCALAR && right.type() == Type.SCALAR ? Type.SCALAR : Type.VECTOR; }
  }
  record Aggregate(String op, Expr parameter, Expr of, boolean without, List<String> labels) implements Expr { public Type type() { return Type.VECTOR; } }
  record Call(String name, List<Expr> args) implements Expr { public Type type() { return name.equals("scalar") || name.equals("time") || name.equals("pi") ? Type.SCALAR : Type.VECTOR; } }

  enum Card { ONE_TO_ONE, MANY_TO_ONE, ONE_TO_MANY }
  /** Comment apparier les séries des deux côtés d'une opération. */
  record Matching(boolean on, List<String> labels, Card card, List<String> include) {
    static final Matching DEFAULT = new Matching(false, List.of(), Card.ONE_TO_ONE, List.of());
  }
}
