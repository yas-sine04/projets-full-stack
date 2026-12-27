package fr.pouls.query;

import com.google.re2j.PatternSyntaxException;
import fr.pouls.query.Expr.Card;
import fr.pouls.query.Expr.Matching;
import fr.pouls.query.Expr.Type;
import fr.pouls.store.Labels;
import fr.pouls.store.Matcher;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Analyse le langage de Prometheus (PromQL), par descente récursive. */
public final class Parser {
  private static final Set<String> AGGREGATES = Set.of("sum", "avg", "min", "max", "count", "group", "stddev", "stdvar", "topk", "bottomk", "quantile");
  private static final Set<String> COMPARISONS = Set.of("==", "!=", ">", "<", ">=", "<="), SETS = Set.of("and", "or", "unless");
  private static final Map<String, Integer> PRIORITY = Map.ofEntries(Map.entry("or", 1), Map.entry("and", 2), Map.entry("unless", 2), Map.entry("==", 3), Map.entry("!=", 3), Map.entry(">", 3), Map.entry("<", 3),
      Map.entry(">=", 3), Map.entry("<=", 3), Map.entry("+", 4), Map.entry("-", 4), Map.entry("*", 5), Map.entry("/", 5), Map.entry("%", 5), Map.entry("atan2", 5), Map.entry("^", 6));
  private static final int DEPTH = 100;

  private enum Kind { WORD, NUMBER, DURATION, TEXT, SIGN, END }
  private record Token(Kind kind, String text, int at) {
    boolean is(String s) { return (kind == Kind.SIGN || kind == Kind.WORD) && text.equals(s); }
  }

  private final String source;
  private final List<Token> tokens = new ArrayList<>();
  private int next, depth;

  private Parser(String source) { this.source = source; }

  public static Expr parse(String source) {
    if (source.length() > 10_000) throw new QueryException("Requête trop longue.");
    var p = new Parser(source);
    p.scan();
    if (p.peek().kind == Kind.END) throw new QueryException("La requête est vide.");
    var e = p.expression(1);
    if (p.peek().kind != Kind.END) throw p.unexpected();
    return e;
  }

  // Découpage en mots

  private void scan() {
    int i = 0, n = source.length(), brackets = 0;
    while (i < n) {
      char c = source.charAt(i);
      int start = i;
      if (Character.isWhitespace(c)) { i++; continue; }
      if (c == '#') { while (i < n && source.charAt(i) != '\n') i++; continue; }
      if (c == '"' || c == '\'' || c == '`') {
        var s = new StringBuilder();
        for (i++; ; i++) {
          if (i >= n) throw at(start, "Guillemet jamais refermé");
          char d = source.charAt(i);
          if (d == c) break;
          if (d == '\\' && c != '`') {
            if (++i >= n) throw at(start, "Guillemet jamais refermé");
            char e = source.charAt(i);
            switch (e) { case 'n' -> s.append('\n'); case 't' -> s.append('\t'); case 'r' -> s.append('\r'); case '\\', '"', '\'' -> s.append(e); default -> throw at(i, "Échappement inconnu : \\" + e); }
          } else s.append(d);
        }
        i++;
        tokens.add(new Token(Kind.TEXT, s.toString(), start));
      } else if (digit(c) || c == '.' && i + 1 < n && digit(source.charAt(i + 1))) {
        while (i < n && (Character.isLetterOrDigit(source.charAt(i)) || source.charAt(i) == '.' || (source.charAt(i) == '+' || source.charAt(i) == '-') && Character.toLowerCase(source.charAt(i - 1)) == 'e' && !source.startsWith("0x", start))) i++;
        var word = source.substring(start, i);
        tokens.add(new Token(word.matches("(\\d+(ms|[smhdwy]))+") ? Kind.DURATION : Kind.NUMBER, word, start));
      } else if (Character.isLetter(c) && c < 128 || c == '_' || c == ':' && brackets == 0) {
        while (i < n && (source.charAt(i) < 128 && Character.isLetterOrDigit(source.charAt(i)) || source.charAt(i) == '_' || source.charAt(i) == ':')) i++;
        tokens.add(new Token(Kind.WORD, source.substring(start, i), start));
      } else {
        var two = i + 1 < n ? source.substring(i, i + 2) : "";
        if (Set.of("==", "!=", ">=", "<=", "=~", "!~").contains(two)) i += 2;
        else if ("+-*/%^()[]{},=<>:@".indexOf(c) >= 0) i++;
        else throw at(i, "Caractère inattendu : " + c);
        if (c == '[') brackets++;
        if (c == ']') brackets--;
        tokens.add(new Token(Kind.SIGN, source.substring(start, i), start));
      }
    }
    tokens.add(new Token(Kind.END, "", n));
  }

  private static boolean digit(char c) { return c >= '0' && c <= '9'; }
  private static QueryException at(int position, String message) { return new QueryException(message + " (caractère " + (position + 1) + ")."); }
  private QueryException unexpected() { return peek().kind == Kind.END ? new QueryException("La requête s'arrête trop tôt.") : at(peek().at, "« " + peek().text + " » n'a pas sa place ici"); }
  private Token peek() { return tokens.get(next); }
  private Token take() { return tokens.get(next++); }
  private boolean accept(String s) { if (!peek().is(s)) return false; next++; return true; }
  private void expect(String s) { if (!accept(s)) throw peek().kind == Kind.END ? new QueryException("Il manque « " + s + " » à la fin.") : at(peek().at, "« " + s + " » attendu avant « " + peek().text + " »"); }

  // Grammaire

  private Expr expression(int least) {
    if (++depth > DEPTH) throw new QueryException("Requête trop imbriquée.");
    var left = unary();
    while (true) {
      var token = peek();
      var op = token.kind == Kind.WORD ? token.text.toLowerCase() : token.text;
      var priority = token.kind == Kind.SIGN || token.kind == Kind.WORD ? PRIORITY.get(op) : null;
      if (priority == null || priority < least) break;
      next++;
      boolean bool = false;
      if (peek().is("bool")) { if (!COMPARISONS.contains(op)) throw at(peek().at, "bool ne va qu'avec une comparaison"); next++; bool = true; }
      var matching = matching(op);
      var right = expression(op.equals("^") ? priority : priority + 1);
      left = binary(token, op, left, right, bool, matching);
    }
    depth--;
    return left;
  }

  private Expr binary(Token at, String op, Expr left, Expr right, boolean bool, Matching matching) {
    for (var side : List.of(left, right)) if (side.type() != Type.SCALAR && side.type() != Type.VECTOR) throw at(at.at, "« " + op + " » attend des nombres ou des séries, pas " + side.type().words);
    boolean scalars = left.type() == Type.SCALAR && right.type() == Type.SCALAR, oneScalar = left.type() == Type.SCALAR || right.type() == Type.SCALAR;
    if (SETS.contains(op) && oneScalar) throw at(at.at, "« " + op + " » se fait entre deux ensembles de séries");
    if (scalars && COMPARISONS.contains(op) && !bool) throw at(at.at, "Entre deux nombres, écrire « " + op + " bool »");
    if (matching != null && oneScalar) throw at(at.at, "on et ignoring n'ont de sens qu'entre deux ensembles de séries");
    return new Expr.Binary(op, left, right, bool, matching == null ? Matching.DEFAULT : matching);
  }

  private Matching matching(String op) {
    if (!peek().is("on") && !peek().is("ignoring")) return null;
    boolean on = take().text.equals("on");
    var labels = labels();
    var card = Card.ONE_TO_ONE;
    List<String> include = List.of();
    if (peek().is("group_left") || peek().is("group_right")) {
      if (SETS.contains(op)) throw at(peek().at, "« " + op + " » n'accepte pas " + peek().text);
      card = take().text.equals("group_left") ? Card.MANY_TO_ONE : Card.ONE_TO_MANY;
      if (peek().is("(")) include = labels();
      for (var l : include) if (on && labels.contains(l)) throw at(peek().at, "« " + l + " » est à la fois dans on et dans le groupe");
    }
    return new Matching(on, labels, card, include);
  }

  private List<String> labels() {
    expect("(");
    var out = new ArrayList<String>();
    while (!accept(")")) {
      if (peek().kind != Kind.WORD && peek().kind != Kind.TEXT) throw unexpected();
      out.add(take().text);
      if (!peek().is(")")) expect(",");
    }
    return List.copyOf(out);
  }

  private Expr unary() {
    if (peek().is("-") || peek().is("+")) {
      var sign = take();
      var of = expression(PRIORITY.get("^"));
      if (of.type() != Type.SCALAR && of.type() != Type.VECTOR) throw at(sign.at, "Un signe s'applique à des nombres ou des séries");
      if (sign.text.equals("+")) return of;
      return of instanceof Expr.Number n ? new Expr.Number(-n.value()) : new Expr.Negate(of);
    }
    return postfix(primary());
  }

  private Expr postfix(Expr e) {
    boolean moved = false;
    while (true) {
      var token = peek();
      if (accept("[")) {
        long range = duration();
        if (accept(":")) {
          long step = peek().is("]") ? 0 : duration();
          expect("]");
          if (e.type() != Type.VECTOR && e.type() != Type.SCALAR) throw at(token.at, "Une sous-requête part de séries, pas de " + e.type().words);
          e = new Expr.Subquery(e, range, step, 0);
          moved = false;
        } else {
          expect("]");
          if (!(e instanceof Expr.Select s) || s.range() > 0 || moved) throw at(token.at, "Une durée entre crochets suit directement un nom de mesure (sinon : [5m:1m])");
          e = new Expr.Select(s.matchers(), range, 0);
        }
      } else if (accept("offset")) {
        boolean back = accept("-");
        long by = duration() * (back ? -1 : 1);
        if (moved) throw at(token.at, "offset est déjà donné");
        moved = true;
        e = switch (e) {
          case Expr.Select s -> new Expr.Select(s.matchers(), s.range(), by);
          case Expr.Subquery s -> new Expr.Subquery(s.of(), s.range(), s.step(), by);
          default -> throw at(token.at, "offset suit un nom de mesure ou une sous-requête");
        };
      } else if (peek().is("@")) {
        throw at(token.at, "Le modificateur @ n'est pas pris en charge");
      } else return e;
    }
  }

  private long duration() {
    var token = take();
    long ms;
    if (token.kind == Kind.DURATION) ms = milliseconds(token.text);
    else if (token.kind == Kind.NUMBER) ms = (long) (number(token) * 1000);
    else { next--; throw token.kind == Kind.END ? unexpected() : at(token.at, "Une durée est attendue, comme 5m ou 1h30m"); }
    if (ms <= 0 || ms > 10L * 365 * 86_400_000) throw at(token.at, "Durée hors limites");
    return ms;
  }

  /** « 1h30m » en millisecondes. */
  public static long milliseconds(String text) {
    long total = 0;
    var m = java.util.regex.Pattern.compile("(\\d{1,12})(ms|[smhdwy])").matcher(text);
    int end = 0;
    while (m.find() && m.start() == end) {
      end = m.end();
      total += Long.parseLong(m.group(1)) * switch (m.group(2)) { case "ms" -> 1L; case "s" -> 1000L; case "m" -> 60_000L; case "h" -> 3_600_000L; case "d" -> 86_400_000L; case "w" -> 7 * 86_400_000L; default -> 365 * 86_400_000L; };
    }
    if (end != text.length() || end == 0) throw new QueryException("Durée illisible : " + text);
    return total;
  }

  private static double number(Token token) {
    try {
      return token.text.toLowerCase().startsWith("0x") ? Long.parseLong(token.text.substring(2), 16) : Double.parseDouble(token.text.matches(".*[dDfF]") ? "x" : token.text);
    } catch (NumberFormatException e) {
      throw at(token.at, "Nombre illisible : " + token.text);
    }
  }

  private Expr primary() {
    var token = take();
    switch (token.kind) {
      case NUMBER -> { return new Expr.Number(number(token)); }
      case DURATION -> { return new Expr.Number(milliseconds(token.text) / 1000.0); }
      case TEXT -> { return new Expr.Text(token.text); }
      case SIGN -> {
        if (token.text.equals("(")) { var e = expression(1); expect(")"); return e; }
        if (token.text.equals("{")) return new Expr.Select(matchers(null, token), 0, 0);
      }
      case WORD -> {
        var word = token.text;
        if (word.equalsIgnoreCase("inf")) return new Expr.Number(Double.POSITIVE_INFINITY);
        if (word.equalsIgnoreCase("nan")) return new Expr.Number(Double.NaN);
        if (AGGREGATES.contains(word) && (peek().is("(") || peek().is("by") || peek().is("without"))) return aggregate(token);
        if (peek().is("(")) return call(token);
        if (PRIORITY.containsKey(word) || Set.of("by", "without", "on", "ignoring", "group_left", "group_right", "bool", "offset").contains(word)) break;
        if (accept("{")) return new Expr.Select(matchers(word, token), 0, 0);
        return new Expr.Select(List.of(Matcher.of(Labels.NAME, Matcher.Op.EQUAL, word)), 0, 0);
      }
      default -> {}
    }
    next--;
    throw unexpected();
  }

  private List<Matcher> matchers(String name, Token start) {
    var out = new ArrayList<Matcher>();
    if (name != null) out.add(Matcher.of(Labels.NAME, Matcher.Op.EQUAL, name));
    while (!accept("}")) {
      var label = take();
      if (label.kind != Kind.WORD && label.kind != Kind.TEXT) { next--; throw unexpected(); }
      if (label.kind == Kind.TEXT && (peek().is(",") || peek().is("}"))) {
        out.add(Matcher.of(Labels.NAME, Matcher.Op.EQUAL, label.text));
      } else {
        var sign = take();
        var op = java.util.Arrays.stream(Matcher.Op.values()).filter(o -> sign.is(o.sign)).findFirst().orElse(null);
        if (op == null) { next--; throw peek().kind == Kind.END ? unexpected() : at(sign.at, "Après « " + label.text + " », il faut =, !=, =~ ou !~"); }
        var value = take();
        if (value.kind != Kind.TEXT) { next--; throw peek().kind == Kind.END ? unexpected() : at(value.at, "La valeur d'une étiquette s'écrit entre guillemets"); }
        try {
          out.add(Matcher.of(label.text, op, value.text));
        } catch (PatternSyntaxException e) {
          throw at(value.at, "Expression régulière invalide : " + e.getDescription());
        }
      }
      if (!peek().is("}")) expect(",");
    }
    if (out.stream().allMatch(m -> m.matches(""))) throw at(start.at, "Il faut au moins un nom de mesure ou une étiquette non vide : cette sélection prendrait tout");
    return List.copyOf(out);
  }

  private Expr aggregate(Token token) {
    boolean grouped = false, without = false;
    List<String> labels = List.of();
    if (!peek().is("(")) { without = take().text.equals("without"); labels = labels(); grouped = true; }
    var args = arguments();
    if (!grouped && (peek().is("by") || peek().is("without"))) { without = take().text.equals("without"); labels = labels(); }
    boolean parameter = Set.of("topk", "bottomk", "quantile").contains(token.text);
    if (args.size() != (parameter ? 2 : 1)) throw at(token.at, token.text + (parameter ? " attend un nombre puis des séries" : " attend des séries, et rien d'autre"));
    if (parameter && args.getFirst().type() != Type.SCALAR) throw at(token.at, "Le premier paramètre de " + token.text + " est un nombre");
    if (args.getLast().type() != Type.VECTOR) throw at(token.at, token.text + " s'applique à " + Type.VECTOR.words + ", pas à " + args.getLast().type().words);
    return new Expr.Aggregate(token.text, parameter ? args.getFirst() : null, args.getLast(), without, labels);
  }

  private List<Expr> arguments() {
    expect("(");
    var args = new ArrayList<Expr>();
    while (!accept(")")) {
      args.add(expression(1));
      if (!peek().is(")")) expect(",");
    }
    return List.copyOf(args);
  }

  private Expr call(Token token) {
    var f = Functions.SIGNATURES.get(token.text);
    if (f == null) throw at(token.at, "Fonction inconnue : " + token.text);
    var args = arguments();
    if (args.size() < f.least() || args.size() > f.most()) throw at(token.at, token.text + " attend " + (f.least() == f.most() ? f.least() : f.least() + " à " + (f.most() == Integer.MAX_VALUE ? "plusieurs" : f.most())) + " paramètre(s), pas " + args.size());
    for (int i = 0; i < args.size(); i++) {
      var wanted = f.types().get(Math.min(i, f.types().size() - 1));
      if (args.get(i).type() != wanted) throw at(token.at, "Le paramètre " + (i + 1) + " de " + token.text + " doit être " + wanted.words + ", pas " + args.get(i).type().words);
    }
    return new Expr.Call(token.text, args);
  }
}
