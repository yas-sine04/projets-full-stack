package fr.carreau.engine;

import fr.carreau.engine.Token.Kind;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Découpe une formule en éléments. Le texte commence par « = ». */
final class Lexer {
  // Une référence n'est ni suivie d'une lettre, ni d'une parenthèse : ce serait un nom de fonction.
  private static final Pattern REF = Pattern.compile("\\$?[A-Za-z]{1,2}\\$?[1-9]\\d{0,3}(?![\\p{L}\\p{N}_.(])");
  private static final Pattern NAME = Pattern.compile("\\p{L}[\\p{L}\\p{N}_.]*");
  private static final Pattern NUMBER = Pattern.compile("(\\d+(,\\d+)?|,\\d+)([eE][+-]?\\d{1,3})?");
  private static final Pattern TEXT = Pattern.compile("\"([^\"]|\"\")*+\"");
  private static final Pattern OPERATOR = Pattern.compile("<=|>=|<>|[-+*/^&=<>%]");

  private Lexer() {}

  static List<Token> tokens(String formula) throws SyntaxException {
    var tokens = new ArrayList<Token>();
    int at = 1;
    while (at < formula.length()) {
      char c = formula.charAt(at);
      if (Character.isWhitespace(c) || c == '\u00a0' || c == '\u202f') {
        at++;
        continue;
      }
      var token = read(formula, at, c);
      tokens.add(token);
      at = token.end();
    }
    tokens.add(new Token(Kind.END, "", at, at));
    return tokens;
  }

  private static Token read(String formula, int at, char c) throws SyntaxException {
    switch (c) {
      case '(': return new Token(Kind.OPEN, "(", at, at + 1);
      case ')': return new Token(Kind.CLOSE, ")", at, at + 1);
      case ';': return new Token(Kind.SEPARATOR, ";", at, at + 1);
      case ':': return new Token(Kind.COLON, ":", at, at + 1);
      case '#':
        for (var error : Value.Err.values()) {
          if (formula.startsWith(error.code(), at)) return new Token(Kind.ERROR, error.code(), at, at + error.code().length());
        }
        throw new SyntaxException(Value.Err.SYNTAX);
      default:
    }
    Matcher m;
    if ((m = match(REF, formula, at)) != null && RefText.parse(m.group()).isPresent()) return token(Kind.REF, m);
    if ((m = match(NAME, formula, at)) != null) return token(Kind.NAME, m);
    if ((m = match(NUMBER, formula, at)) != null) return token(Kind.NUMBER, m);
    if ((m = match(TEXT, formula, at)) != null) return token(Kind.TEXT, m);
    if ((m = match(OPERATOR, formula, at)) != null) return token(Kind.OPERATOR, m);
    throw new SyntaxException(Value.Err.SYNTAX);
  }

  private static Matcher match(Pattern pattern, String formula, int at) {
    var matcher = pattern.matcher(formula).region(at, formula.length()).useTransparentBounds(true);
    return matcher.lookingAt() ? matcher : null;
  }

  private static Token token(Kind kind, Matcher m) {
    return new Token(kind, m.group(), m.start(), m.end());
  }
}
