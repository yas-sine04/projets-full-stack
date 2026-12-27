package fr.pli.imap;

import fr.pli.smtp.Wire;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Une commande IMAP découpée : mots, chaînes et listes. Un caractère vaut un octet. */
final class Command {
  static final class Bad extends RuntimeException {
    private static final long serialVersionUID = 1;
    /** L'étiquette de la commande fautive, quand elle a été lue : sans elle, le logiciel attendrait la réponse pour toujours. */
    final String tag;
    Bad(String m) { this(null, m); }
    Bad(String tag, String m) { super(m, null, false, false); this.tag = tag; }
  }
  /** quoted : écrit entre guillemets ou en longueur annoncée ; NIL n'y est pas spécial. */
  record Word(String text, boolean quoted) {}
  /** Un littéral tient la place d'un seul caractère, hors de l'octet : 0x1000 + son rang. */
  private static final char LITERAL = 0x1000;

  final String tag;
  String name;
  private final List<Object> args;
  private int next;

  private Command(String tag, String name, List<Object> args) { this.tag = tag; this.name = name; this.args = args; }

  /** null : la personne est partie. */
  static Command read(Wire wire, int max, boolean known) throws IOException {
    var text = new StringBuilder();
    var literals = new ArrayList<String>();
    while (true) {
      var line = wire.line(65_536);
      if (line == null) return null;
      text.append(line);
      if (text.length() > 262_144 || literals.size() > 1000) throw new IOException("commande trop longue");
      int open = line.endsWith("}") ? line.lastIndexOf('{') : -1;
      if (open < 0 || !line.substring(open).matches("\\{\\d{1,10}\\+?}")) break;
      boolean waiting = !line.endsWith("+}");
      long size = Long.parseLong(line.substring(open + 1, line.length() - (waiting ? 1 : 2)));
      if (size > (known ? max : 1000)) {
        if (!waiting) { if (size > 4L * max) throw new IOException("littéral trop gros"); wire.skip(size); wire.line(65_536); }
        throw new Bad(tag(text), (known ? "[TOOBIG] " : "") + "Trop gros");
      }
      if (waiting) wire.say("+ Allez-y");
      text.setLength(text.length() - (line.length() - open));
      text.append((char) (LITERAL + literals.size()));
      literals.add(new String(wire.bytes((int) size), StandardCharsets.ISO_8859_1));
    }
    var p = new Reader(text.toString(), literals);
    var tag = p.word();
    var name = p.word();
    if (tag == null || name == null) throw new Bad(tag(text), "Commande incomplète");
    try { return new Command(tag, name.toUpperCase(Locale.ROOT), p.list(false)); } catch (Bad e) { throw new Bad(tag(text), e.getMessage()); }
  }
  private static String tag(CharSequence line) { var first = line.toString().split(" ", 2)[0]; return first.matches("[\\x21-\\x7e&&[^(){%*\"\\\\+]]{1,100}") ? first : null; }

  private static final class Reader {
    final String s;
    final List<String> literals;
    int at, depth;
    Reader(String s, List<String> literals) { this.s = s; this.literals = literals; }
    String word() {
      int from = at;
      while (at < s.length() && s.charAt(at) != ' ') at++;
      var w = s.substring(from, at++);
      return w.isEmpty() ? null : w;
    }
    List<Object> list(boolean inside) {
      if (++depth > 50) throw new Bad("Trop de parenthèses");
      var out = new ArrayList<>();
      while (true) {
        if (at >= s.length()) { if (inside) throw new Bad("Il manque une parenthèse"); return out; }
        char c = s.charAt(at);
        if (c == ' ') { at++; continue; }
        if (c == ')') { if (!inside) throw new Bad("Parenthèse en trop"); at++; depth--; return out; }
        if (c == '(') { at++; out.add(list(true)); continue; }
        if (c >= LITERAL) { at++; out.add(new Word(literals.get(c - LITERAL), true)); continue; }
        var w = new StringBuilder();
        if (c == '"') {
          for (at++; ; at++) {
            if (at >= s.length()) throw new Bad("Il manque un guillemet");
            c = s.charAt(at);
            if (c == '"') { at++; break; }
            if (c == '\\' && at + 1 < s.length()) c = s.charAt(++at);
            w.append(c);
          }
          out.add(new Word(w.toString(), true));
          continue;
        }
        while (at < s.length() && " ()".indexOf(s.charAt(at)) < 0) {
          c = s.charAt(at++);
          if (c >= LITERAL) { w.append(literals.get(c - LITERAL)); continue; }
          w.append(c);
          // BODY[HEADER.FIELDS (From To)] : tout ce qui est entre crochets fait partie du mot.
          if (c == '[') while (at < s.length() && w.charAt(w.length() - 1) != ']') { c = s.charAt(at++); if (c >= LITERAL) w.append('"').append(literals.get(c - LITERAL)).append('"'); else w.append(c); }
        }
        out.add(new Word(w.toString(), false));
      }
    }
  }

  boolean more() { return next < args.size(); }
  Object peek() { return more() ? args.get(next) : null; }
  String text() { if (next < args.size() && args.get(next) instanceof Word w) { next++; return w.text; } throw new Bad("Il manque un argument"); }
  /** Texte accentué, écrit en UTF-8. */
  String utf8() { return utf8(text()); }
  static String utf8(String latin) { return new String(latin.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8); }
  String upper() { return text().toUpperCase(Locale.ROOT); }
  String folder() { return folderName(text()); }
  @SuppressWarnings("unchecked") List<Object> list() { if (more() && args.get(next) instanceof List<?> l) { next++; return (List<Object>) l; } throw new Bad("Il manque une liste"); }
  List<Object> rest() { var r = args.subList(next, args.size()); next = args.size(); return r; }
  void end() { if (more()) throw new Bad("Argument en trop"); }
  static List<String> words(List<Object> l) { return l.stream().map(o -> { if (o instanceof Word w) return w.text; throw new Bad("Liste inattendue"); }).toList(); }

  // Les noms de dossiers voyagent dans un UTF-7 à la façon d'IMAP : « Envoyés » s'écrit « Envoy&AOk-s ».

  static String folderName(String s) {
    var out = new StringBuilder();
    for (int i = 0; i < s.length(); i++) {
      if (s.charAt(i) != '&') { out.append(s.charAt(i)); continue; }
      int end = s.indexOf('-', i);
      if (end < 0) return utf8(s);
      if (end == i + 1) out.append('&');
      else try { out.append(new String(java.util.Base64.getDecoder().decode(s.substring(i + 1, end).replace(',', '/')), StandardCharsets.UTF_16BE)); } catch (IllegalArgumentException e) { throw new Bad("Nom de dossier mal écrit"); }
      i = end;
    }
    // Certains logiciels écrivent directement en UTF-8.
    return out.chars().allMatch(c -> c < 256) && out.chars().anyMatch(c -> c > 127) && !s.contains("&") ? utf8(out.toString()) : out.toString();
  }
  static String wireName(String name) {
    var out = new StringBuilder();
    var wide = new StringBuilder();
    for (int i = 0; i <= name.length(); i++) {
      char c = i < name.length() ? name.charAt(i) : 0;
      if (i < name.length() && (c < 32 || c > 126)) { wide.append(c); continue; }
      if (!wide.isEmpty()) { out.append('&').append(java.util.Base64.getEncoder().withoutPadding().encodeToString(wide.toString().getBytes(StandardCharsets.UTF_16BE)).replace('/', ',')).append('-'); wide.setLength(0); }
      if (i < name.length()) out.append(c == '&' ? "&-" : Character.toString(c));
    }
    return Shape.string(out.toString());
  }

  /** « 1:4,7,9:* » : des intervalles. L'étoile vaut le plus grand numéro. */
  record Numbers(List<long[]> ranges) {
    static Numbers parse(String s, long last) {
      var out = new ArrayList<long[]>();
      for (var part : s.split(",", -1)) {
        if (!part.matches("(?:[1-9]\\d{0,9}|\\*)(?::(?:[1-9]\\d{0,9}|\\*))?")) throw new Bad("Numéros mal écrits : " + s);
        var ends = part.split(":");
        long a = ends[0].equals("*") ? last : Long.parseLong(ends[0]), b = ends.length == 1 ? a : ends[1].equals("*") ? last : Long.parseLong(ends[1]);
        out.add(new long[] {Math.min(a, b), Math.max(a, b)});
      }
      return new Numbers(out);
    }
    boolean has(long n) { for (var r : ranges) if (n >= r[0] && n <= r[1]) return true; return false; }
  }
}
