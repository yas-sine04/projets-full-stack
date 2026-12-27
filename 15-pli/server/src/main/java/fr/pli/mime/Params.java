package fr.pli.mime;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** « valeur; nom=valeur; … » : Content-Type et Content-Disposition. */
public record Params(String value, List<Map.Entry<String, String>> raw) {

  static Params parse(String s) {
    var list = new ArrayList<Map.Entry<String, String>>();
    int at = s.indexOf(';');
    var value = (at < 0 ? s : s.substring(0, at)).replaceAll("\\([^)]*\\)", "").strip();
    while (at >= 0 && at < s.length()) {
      at++;
      int eq = at;
      while (eq < s.length() && s.charAt(eq) != '=' && s.charAt(eq) != ';') eq++;
      if (eq >= s.length() || s.charAt(eq) == ';') { at = eq; continue; }
      var name = s.substring(at, eq).strip();
      int i = eq + 1;
      while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
      var v = new StringBuilder();
      if (i < s.length() && s.charAt(i) == '"') {
        for (i++; i < s.length() && s.charAt(i) != '"'; i++) { if (s.charAt(i) == '\\' && i + 1 < s.length()) i++; v.append(s.charAt(i)); }
        while (i < s.length() && s.charAt(i) != ';') i++;
      } else {
        while (i < s.length() && s.charAt(i) != ';') v.append(s.charAt(i++));
        int comment = v.indexOf("(");
        if (comment >= 0) v.setLength(comment);
        v = new StringBuilder(v.toString().strip());
      }
      if (!name.isEmpty()) list.add(Map.entry(name, v.toString()));
      at = i;
    }
    return new Params(value, list);
  }

  /** Une valeur, morceaux recollés et accents décodés (RFC 2231), ou mots encodés comme le font bien des logiciels. */
  public String get(String name) {
    var pieces = new TreeMap<Integer, Map.Entry<Boolean, String>>();
    for (var e : raw) {
      var n = e.getKey().toLowerCase();
      if (n.equals(name)) return Words.decode(Headers.fromBytes(e.getValue()));
      if (!n.startsWith(name + "*")) continue;
      var rest = n.substring(name.length() + 1);
      boolean coded = rest.isEmpty() || rest.endsWith("*");
      if (rest.endsWith("*")) rest = rest.substring(0, rest.length() - 1);
      try { pieces.put(rest.isEmpty() ? 0 : Integer.parseInt(rest), Map.entry(coded, e.getValue())); } catch (NumberFormatException x) { /* étrange : ignoré */ }
    }
    if (pieces.isEmpty()) return null;
    String charset = null;
    var bytes = new ByteArrayOutputStream();
    boolean first = true;
    for (var p : pieces.values()) {
      var v = p.getValue();
      if (first && p.getKey()) { var cut = v.split("'", 3); if (cut.length == 3) { charset = cut[0]; v = cut[2]; } }
      first = false;
      for (int i = 0; i < v.length(); i++) {
        int c = v.charAt(i);
        if (p.getKey() && c == '%' && i + 2 < v.length() && Character.digit(v.charAt(i + 1), 16) >= 0 && Character.digit(v.charAt(i + 2), 16) >= 0) { c = Integer.parseInt(v.substring(i + 1, i + 3), 16); i += 2; }
        bytes.write(c);
      }
    }
    return Coding.text(bytes.toByteArray(), charset);
  }

  /** Comme IMAP les annonce : les valeurs en morceaux ou codées à la façon de la RFC 2231 sont rendues entières, en UTF-8. */
  public Map<String, String> whole() {
    var out = new LinkedHashMap<String, String>();
    for (var e : raw) {
      int star = e.getKey().indexOf('*');
      if (star <= 0) out.putIfAbsent(e.getKey(), e.getValue());
      else { var name = e.getKey().substring(0, star); var v = get(name.toLowerCase()); if (v != null) out.putIfAbsent(name, new String(v.getBytes(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1)); }
    }
    return out;
  }
}
