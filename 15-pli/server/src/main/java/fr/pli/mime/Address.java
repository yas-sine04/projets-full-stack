package fr.pli.mime;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Une adresse d'en-tête. Dans un groupe (« amis: a@x, b@y; »), host est nul au début (box = nom) et à la fin (tout est nul). */
public record Address(String name, String box, String host) {
  private static final Pattern VALID = Pattern.compile("[^\\s@<>,;:\"()\\[\\]\\\\\\x00-\\x1f]{1,64}@[\\p{L}\\p{N}]([\\p{L}\\p{N}.-]{0,250}[\\p{L}\\p{N}])?");

  public static boolean valid(String s) { return s != null && s.length() < 255 && VALID.matcher(s).matches() && !s.contains("..") && !s.startsWith("."); }

  public String email() { return box == null || host == null ? "" : host.isEmpty() ? box : box + "@" + host; }
  /** Prêt à mettre dans un en-tête. */
  public String header() {
    if (name == null || name.isBlank()) return email();
    boolean ascii = name.chars().allMatch(c -> c < 127 && c >= 32) && !name.contains("=?");
    return (ascii ? "\"" + name.replaceAll("[\\\\\"]", "\\\\$0") + "\"" : Words.encode(name)) + " <" + email() + ">";
  }

  /** Les vraies adresses, noms décodés. */
  public static List<Address> list(String header) {
    if (header == null) return List.of();
    return parse(header).stream().filter(a -> a.box != null && a.host != null).map(a -> new Address(a.name == null ? null : clean(Words.decode(a.name)), a.box, a.host)).toList();
  }
  private static String clean(String s) { return s.replaceAll("\\p{Cntrl}|[\\u202a-\\u202e\\u2066-\\u2069]", "").strip(); }

  public static List<Address> parse(String s) {
    var out = new ArrayList<Address>();
    var p = new Lexer(s);
    boolean group = false;
    while (true) {
      p.blank();
      if (p.done()) break;
      char c = p.peek();
      if (c == ',') { p.at++; continue; }
      if (c == ';') { p.at++; if (group) out.add(new Address(null, null, null)); group = false; continue; }
      p.comment = null;
      var words = new StringBuilder();
      String box = null, host = null;
      while (true) {
        int before = p.at;
        p.blank();
        if (p.done() || p.peek() == ',' || p.peek() == ';') break;
        // « J. P. Dupont » sans guillemets : le nom garde ses espaces, l'adresse perd les siens.
        boolean apart = p.at > before;
        c = p.peek();
        if (c == '<') {
          p.at++;
          p.blank();
          // Route d'un autre âge : <@a,@b:qui@ou>
          if (!p.done() && p.peek() == '@') { int colon = s.indexOf(':', p.at), close = s.indexOf('>', p.at); if (colon > 0 && (close < 0 || colon < close)) p.at = colon + 1; }
          box = p.local(">");
          host = "";
          if (!p.done() && p.peek() == '@') { p.at++; host = p.host(); }
          int close = s.indexOf('>', p.at);
          p.at = close < 0 ? s.length() : close + 1;
          p.blank();
          while (!p.done() && p.peek() != ',' && p.peek() != ';') p.at++;
          break;
        }
        if (c == ':' && !group && !words.isEmpty()) { p.at++; group = true; out.add(new Address(null, words.toString(), null)); words.setLength(0); box = null; host = null; words = null; break; }
        if (c == '@') { p.at++; box = words.toString().replace(" ", ""); host = p.host(); words.setLength(0); continue; }
        var w = p.word();
        if (!words.isEmpty() && apart) words.append(' ');
        words.append(w);
      }
      if (words == null) continue;
      if (box != null) out.add(new Address(!words.isEmpty() ? words.toString() : p.comment, box, host));
      else if (!words.isEmpty()) out.add(new Address(p.comment, words.toString(), ""));
    }
    if (group) out.add(new Address(null, null, null));
    return out;
  }

  private static final class Lexer {
    final String s;
    int at;
    String comment;
    Lexer(String s) { this.s = s; }
    boolean done() { return at >= s.length(); }
    char peek() { return s.charAt(at); }
    void blank() {
      while (!done()) {
        if (Character.isWhitespace(peek())) { at++; continue; }
        if (peek() != '(') return;
        int depth = 0;
        var text = new StringBuilder();
        do {
          char c = s.charAt(at++);
          if (c == '\\' && !done()) { text.append(s.charAt(at++)); continue; }
          if (c == '(' && depth++ == 0) continue;
          if (c == ')' && --depth == 0) break;
          text.append(c);
        } while (!done());
        comment = text.toString().strip();
      }
    }
    String word() {
      var out = new StringBuilder();
      if (peek() == '"') {
        for (at++; !done() && peek() != '"'; at++) { if (peek() == '\\' && at + 1 < s.length()) at++; out.append(peek()); }
        if (!done()) at++;
        return out.toString();
      }
      while (!done() && "<>@,;:\"( \t".indexOf(peek()) < 0) out.append(s.charAt(at++));
      if (out.isEmpty()) out.append(s.charAt(at++));
      return out.toString();
    }
    String local(String stop) {
      var out = new StringBuilder();
      while (true) { blank(); if (done() || peek() == '@' || stop.indexOf(peek()) >= 0) return out.toString(); out.append(word()); }
    }
    String host() {
      var out = new StringBuilder();
      while (true) {
        int before = at;
        blank();
        if (done() || "<>,;:\"@".indexOf(peek()) >= 0 || !out.isEmpty() && before != at && peek() != '.' && out.charAt(out.length() - 1) != '.') return out.toString();
        out.append(word());
      }
    }
  }
}
