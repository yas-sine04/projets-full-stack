package fr.carreau.engine;

import fr.carreau.engine.Token.Kind;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Analyse descendante. Priorités usuelles des tableurs, de la plus faible à la plus forte : comparaisons, &, + et -,
 * * et /, ^, signe, %. Comme dans les tableurs, -2^2 vaut donc 4.
 */
final class Parser {
  private static final int MAX_DEPTH = 60;
  private static final List<List<String>> LEVELS = List.of(List.of("=", "<>", "<", "<=", ">", ">="), List.of("&"), List.of("+", "-"), List.of("*", "/"), List.of("^"));

  private final List<Token> tokens;
  private int at;
  private int depth;

  private Parser(List<Token> tokens) {
    this.tokens = tokens;
  }

  static Expr parse(String formula) throws SyntaxException {
    var parser = new Parser(Lexer.tokens(formula));
    var expr = parser.level(0);
    parser.expect(Kind.END);
    return expr;
  }

  private Token peek() {
    return tokens.get(at);
  }

  private Token next() {
    return tokens.get(at++);
  }

  private void expect(Kind kind) throws SyntaxException {
    if (next().kind() != kind) throw new SyntaxException(Value.Err.SYNTAX);
  }

  private Expr level(int level) throws SyntaxException {
    if (level == LEVELS.size()) return unary();
    var left = level(level + 1);
    while (peek().kind() == Kind.OPERATOR && LEVELS.get(level).contains(peek().text())) {
      var operator = next().text();
      left = new Expr.Binary(operator, left, level(level + 1));
    }
    return left;
  }

  private Expr unary() throws SyntaxException {
    if (++depth > MAX_DEPTH) throw new SyntaxException(Value.Err.SYNTAX);
    try {
      if (peek().is("-")) {
        next();
        return new Expr.Negate(unary());
      }
      if (peek().is("+")) {
        next();
        return new Expr.Plus(unary());
      }
      var expr = primary();
      while (peek().is("%")) {
        next();
        expr = new Expr.Percent(expr);
      }
      return expr;
    } finally {
      depth--;
    }
  }

  private Expr primary() throws SyntaxException {
    var token = next();
    switch (token.kind()) {
      case NUMBER:
        var number = Numbers.parse(token.text());
        return new Expr.Constant(number.isPresent() ? new Value.Num(number.get()) : Value.Err.NUM);
      case TEXT:
        return new Expr.Constant(new Value.Text(token.text().substring(1, token.text().length() - 1).replace("\"\"", "\"")));
      case ERROR:
        for (var error : Value.Err.values()) if (error.code().equals(token.text())) return new Expr.Constant(error);
        throw new SyntaxException(Value.Err.SYNTAX);
      case REF:
        var from = RefText.parse(token.text()).orElseThrow().ref();
        if (peek().kind() != Kind.COLON) return new Expr.Cell(from);
        next();
        var end = next();
        if (end.kind() != Kind.REF) throw new SyntaxException(Value.Err.SYNTAX);
        return new Expr.Range(Area.of(from, RefText.parse(end.text()).orElseThrow().ref()));
      case OPEN:
        var inner = level(0);
        expect(Kind.CLOSE);
        return inner;
      case NAME:
        return name(token.text().toUpperCase(Locale.ROOT));
      default:
        throw new SyntaxException(Value.Err.SYNTAX);
    }
  }

  private Expr name(String name) throws SyntaxException {
    if (peek().kind() != Kind.OPEN) {
      if (name.equals("VRAI") || name.equals("FAUX")) return new Expr.Constant(new Value.Bool(name.equals("VRAI")));
      throw new SyntaxException(Value.Err.NAME);
    }
    next();
    var arguments = new ArrayList<Expr>();
    if (peek().kind() == Kind.CLOSE) {
      next();
    } else {
      while (true) {
        arguments.add(level(0));
        var separator = next();
        if (separator.kind() == Kind.CLOSE) break;
        if (separator.kind() != Kind.SEPARATOR) throw new SyntaxException(Value.Err.SYNTAX);
      }
    }
    var function = Function.named(name);
    if (function == null) throw new SyntaxException(Value.Err.NAME);
    if (arguments.size() < function.min() || arguments.size() > function.max()) throw new SyntaxException(Value.Err.SYNTAX);
    return new Expr.Call(function, List.copyOf(arguments));
  }
}
