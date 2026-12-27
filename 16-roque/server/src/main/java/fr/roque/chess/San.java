package fr.roque.chess;

import java.util.regex.Pattern;

/** La notation des coups : Nf3, exd5, O-O, e8=Q+. */
public final class San {
  private static final Pattern FORM = Pattern.compile("([NBRQK]?)([a-h]?)([1-8]?)[x:-]?([a-h][1-8])(?:=?\\(?([NBRQ])\\)?)?");
  private San() {}

  public static String write(Board b, int move) {
    int from = Board.from(move), to = Board.to(move), type = b.squares[from] % 6;
    var out = new StringBuilder();
    if (type == Board.KING && Math.abs(to - from) == 2) out.append(to > from ? "O-O" : "O-O-O");
    else {
      boolean takes = b.squares[to] >= 0 || type == Board.PAWN && (from & 7) != (to & 7);
      if (type == Board.PAWN) { if (takes) out.append((char) ('a' + (from & 7))); }
      else {
        out.append(Board.LETTERS.charAt(type));
        boolean other = false, sameFile = false, sameRank = false;
        for (int m : b.legal()) {
          int f = Board.from(m);
          if (Board.to(m) != to || f == from || b.squares[f] != b.squares[from]) continue;
          other = true; sameFile |= (f & 7) == (from & 7); sameRank |= f >> 3 == from >> 3;
        }
        if (other && (!sameFile || sameRank)) out.append((char) ('a' + (from & 7)));
        if (other && sameFile) out.append((char) ('1' + (from >> 3)));
      }
      if (takes) out.append('x');
      out.append(Board.name(to));
      if (Board.promotion(move) > 0) out.append('=').append(Board.LETTERS.charAt(Board.promotion(move)));
    }
    b.make(move);
    if (b.check()) out.append(b.legal().length == 0 ? '#' : '+');
    b.unmake(move);
    return out.toString();
  }

  /** Le coup légal ainsi noté. 0 s'il n'existe pas ou si plusieurs coups conviennent. */
  public static int read(Board b, String text) {
    var t = text.replaceAll("[+#!?]+$", "").replace("e.p.", "").strip();
    if (t.matches("[0Oo]-?[0Oo](-?[0Oo])?")) {
      int step = t.replaceAll("[^0Oo]", "").length() == 2 ? 2 : -2, k = b.king(b.turn);
      for (int m : b.legal()) if (Board.from(m) == k && Board.to(m) == k + step && b.squares[k] % 6 == Board.KING) return m;
      return 0;
    }
    var f = FORM.matcher(t);
    if (!f.matches()) return 0;
    int type = f.group(1).isEmpty() ? Board.PAWN : Board.LETTERS.indexOf(f.group(1)), to = Board.square(f.group(4)), promotion = f.group(5) == null ? 0 : Board.LETTERS.indexOf(f.group(5)), found = 0;
    for (int m : b.legal()) {
      int from = Board.from(m);
      if (Board.to(m) != to || b.squares[from] % 6 != type || Board.promotion(m) != promotion) continue;
      if (type == Board.KING && Math.abs(to - from) == 2) continue;
      if (!f.group(2).isEmpty() && f.group(2).charAt(0) - 'a' != (from & 7) || !f.group(3).isEmpty() && f.group(3).charAt(0) - '1' != from >> 3) continue;
      if (found != 0) return 0;
      found = m;
    }
    return found;
  }
}
