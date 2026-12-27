package fr.roque.chess;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Le format d'échange des parties. On lit la ligne principale ; variantes et commentaires sont sautés. */
public final class Pgn {
  public record Game(Map<String, String> tags, String fen, List<Integer> moves, String result) {}
  private static final Pattern TAG = Pattern.compile("\\[\\s*(\\w+)\\s+\"((?:[^\"\\\\]|\\\\.)*)\"\\s*\\]");
  private Pgn() {}

  /** Lit la première partie du texte. */
  public static Game read(String text) {
    var tags = new LinkedHashMap<String, String>();
    int i = 0, n = text.length();
    if (n > 0 && text.charAt(0) == '\ufeff') i++;
    for (;;) {
      while (i < n && Character.isWhitespace(text.charAt(i))) i++;
      if (i < n && text.charAt(i) == '%') { while (i < n && text.charAt(i) != '\n') i++; continue; }
      if (i >= n || text.charAt(i) != '[') break;
      var m = TAG.matcher(text).region(i, n);
      if (!m.lookingAt()) throw new IllegalArgumentException("En-tête illisible : " + text.substring(i, Math.min(n, i + 40)).lines().findFirst().orElse(""));
      tags.put(m.group(1), m.group(2).replaceAll("\\\\(.)", "$1"));
      i = m.end();
    }
    var fen = tags.getOrDefault("FEN", Board.START);
    var b = new Board(fen);
    var moves = new ArrayList<Integer>();
    String result = null;
    int depth = 0;
    while (i < n && result == null) {
      char c = text.charAt(i);
      if (c == '{') { int end = text.indexOf('}', i); if (end < 0) throw new IllegalArgumentException("Un commentaire n'est pas fermé"); i = end + 1; continue; }
      if (c == ';' || c == '%' && (i == 0 || text.charAt(i - 1) == '\n')) { while (i < n && text.charAt(i) != '\n') i++; continue; }
      if (c == '(') { depth++; i++; continue; }
      if (c == ')') { if (depth-- == 0) throw new IllegalArgumentException("Une variante se ferme sans s'être ouverte"); i++; continue; }
      if (Character.isWhitespace(c) || c == '.') { i++; continue; }
      if (c == '[' && depth == 0) break;
      int s = i;
      while (i < n && !Character.isWhitespace(text.charAt(i)) && "{}();".indexOf(text.charAt(i)) < 0) i++;
      if (i == s) { i++; continue; }
      var word = text.substring(s, i);
      if (depth > 0) continue;
      if (word.matches("1-0|0-1|1/2-1/2|\\*")) { result = word; break; }
      word = word.replaceFirst("^\\d+\\.+", "");
      if (word.isEmpty() || word.matches("\\d+|\\$\\d+|[!?]+|\\.+")) continue;
      int m = San.read(b, word);
      if (m == 0) throw new IllegalArgumentException("Coup impossible ou ambigu : " + (moves.size() / 2 + 1) + (b.turn == Board.WHITE ? ". " : "… ") + word);
      if (moves.size() >= 1200) throw new IllegalArgumentException("Partie trop longue");
      moves.add(m);
      b.make(m);
    }
    if (depth > 0) throw new IllegalArgumentException("Une variante n'est pas fermée");
    return new Game(tags, fen, moves, result == null ? tags.getOrDefault("Result", "*") : result);
  }

  /** comments : ce que l'on dit après chaque coup (pendule, évaluation), ou null. */
  public static String write(Map<String, String> tags, String fen, List<Integer> moves, List<String> comments, String result) {
    var out = new StringBuilder();
    tags.forEach((k, v) -> out.append('[').append(k).append(" \"").append(v.replace("\\", "\\\\").replace("\"", "\\\"").replaceAll("\\s+", " ")).append("\"]\n"));
    if (!fen.equals(Board.START)) out.append("[SetUp \"1\"]\n[FEN \"").append(fen).append("\"]\n");
    out.append('\n');
    var words = new ArrayList<String>();
    var b = new Board(fen);
    boolean number = true;
    for (int i = 0; i < moves.size(); i++) {
      if (b.turn == Board.WHITE) words.add(b.number + "."); else if (number) words.add(b.number + "...");
      words.add(San.write(b, moves.get(i)));
      b.make(moves.get(i));
      var c = comments == null ? null : comments.get(i);
      number = c != null;
      if (c != null) words.addAll(List.of(("{ " + c + " }").split(" ")));
    }
    words.add(result);
    int width = 0;
    for (var w : words) {
      if (width > 0 && width + 1 + w.length() > 80) { out.append('\n'); width = 0; }
      if (width > 0) { out.append(' '); width++; }
      out.append(w);
      width += w.length();
    }
    return out.append("\n").toString();
  }
}
