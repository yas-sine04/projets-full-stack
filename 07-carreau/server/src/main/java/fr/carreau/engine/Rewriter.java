package fr.carreau.engine;

import fr.carreau.engine.Token.Kind;
import fr.carreau.engine.Structure.Axis;
import java.util.List;

/** Adapte les références d'une formule sans toucher au reste de son texte : espaces, casse et « $ » sont conservés. */
public final class Rewriter {
  private interface Change {
    /** Texte qui remplace une référence, ou une plage si end n'est pas nul. */
    String apply(RefText start, RefText end);
  }

  private Rewriter() {}

  /** Suit une insertion ou une suppression : la formule continue de désigner les mêmes cellules. */
  public static String follow(String input, Structure s) {
    return rewrite(input, (a, b) -> {
      if (b == null) {
        var moved = s.move(a.ref());
        return moved == null ? Value.Err.REF.code() : a.at(moved.row(), moved.col()).toString();
      }
      boolean rows = s.axis() == Axis.ROW;
      int x = rows ? a.ref().row() : a.ref().col();
      int y = rows ? b.ref().row() : b.ref().col();
      var range = s.moveRange(Math.min(x, y), Math.max(x, y));
      if (range == null) return Value.Err.REF.code();
      int first = x <= y ? range[0] : range[1];
      int last = x <= y ? range[1] : range[0];
      return rows ? a.at(first, a.ref().col()) + ":" + b.at(last, b.ref().col()) : a.at(a.ref().row(), first) + ":" + b.at(b.ref().row(), last);
    });
  }

  /** Copie une formule plus loin : les références sans « $ » se décalent d'autant. */
  public static String shift(String input, int rows, int cols) {
    if (rows == 0 && cols == 0) return input;
    return rewrite(input, (a, b) -> {
      var from = shifted(a, rows, cols);
      var to = b == null ? null : shifted(b, rows, cols);
      if (from == null || (b != null && to == null)) return Value.Err.REF.code();
      return b == null ? from.toString() : from + ":" + to;
    });
  }

  private static RefText shifted(RefText r, int rows, int cols) {
    int row = r.ref().row() + (r.fixedRow() ? 0 : rows);
    int col = r.ref().col() + (r.fixedCol() ? 0 : cols);
    return Ref.inGrid(row, col) ? r.at(row, col) : null;
  }

  private static String rewrite(String input, Change change) {
    if (!input.startsWith("=")) return input;
    List<Token> tokens;
    try {
      tokens = Lexer.tokens(input);
    } catch (SyntaxException e) {
      return input; // illisible : on laisse le texte tel que l'utilisateur l'a écrit
    }
    var out = new StringBuilder();
    int copied = 0;
    for (int i = 0; i < tokens.size(); i++) {
      var token = tokens.get(i);
      if (token.kind() != Kind.REF) continue;
      boolean range = tokens.get(i + 1).kind() == Kind.COLON && tokens.get(i + 2).kind() == Kind.REF;
      var last = range ? tokens.get(i + 2) : token;
      var start = RefText.parse(token.text()).orElseThrow();
      var replacement = change.apply(start, range ? RefText.parse(last.text()).orElseThrow() : null);
      boolean same = range ? replacement.equalsIgnoreCase(token.text() + ":" + last.text()) : replacement.equalsIgnoreCase(token.text());
      if (!same) {
        out.append(input, copied, token.start()).append(replacement);
        copied = last.end();
      }
      if (range) i += 2;
    }
    return out.append(input.substring(copied)).toString();
  }
}
