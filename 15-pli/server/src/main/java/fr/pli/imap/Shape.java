package fr.pli.imap;

import fr.pli.mime.Address;
import fr.pli.mime.Params;
import fr.pli.mime.Part;
import java.util.List;

/**
 * L'enveloppe et la structure d'un message, dans l'écriture d'IMAP. Calculées une fois, à l'arrivée. Un caractère vaut un
 * octet : les octets d'origine sont rendus tels quels.
 */
public final class Shape {
  private Shape() {}

  static String string(String s) {
    if (s == null) return "NIL";
    boolean simple = s.length() < 1000;
    for (int i = 0; simple && i < s.length(); i++) { char c = s.charAt(i); simple = c >= 32 && c < 127; }
    if (simple) return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    s = s.replace("\0", "");
    return "{" + s.length() + "}\r\n" + s;
  }

  public static String envelope(Part p) {
    var h = p.headers;
    String from = addresses(p, "From"), sender = addresses(p, "Sender"), reply = addresses(p, "Reply-To");
    return "(" + string(h.latin("Date")) + " " + string(h.latin("Subject")) + " " + from + " " + (sender.equals("NIL") ? from : sender) + " " + (reply.equals("NIL") ? from : reply) + " "
        + addresses(p, "To") + " " + addresses(p, "Cc") + " " + addresses(p, "Bcc") + " " + string(h.latin("In-Reply-To")) + " " + string(h.latin("Message-ID")) + ")";
  }
  private static String addresses(Part p, String header) {
    var out = new StringBuilder();
    // Un en-tête répété : toutes ses adresses.
    for (var f : p.headers.fields) if (f.name().equalsIgnoreCase(header)) for (var a : Address.parse(p.headers.latin(f))) out.append("(").append(string(a.name())).append(" NIL ").append(string(a.box())).append(" ").append(string(a.host())).append(")");
    return out.isEmpty() ? "NIL" : "(" + out + ")";
  }

  /** extended : BODYSTRUCTURE ; sinon BODY, qui s'arrête aux champs de base. */
  public static String structure(Part p, boolean extended) {
    var out = new StringBuilder("(");
    if (p.major.equals("multipart")) {
      if (p.children.isEmpty()) out.append("(\"text\" \"plain\" (\"charset\" \"us-ascii\") NIL NIL \"7bit\" 0 0").append(extended ? " NIL NIL NIL NIL" : "").append(")");
      for (var c : p.children) out.append(structure(c, extended));
      out.append(" ").append(string(p.minor));
      if (extended) out.append(" ").append(params(p.type)).append(" ").append(disposition(p)).append(" ").append(language(p)).append(" ").append(string(p.headers.latin("Content-Location")));
      return out.append(")").toString();
    }
    out.append(string(p.major)).append(" ").append(string(p.minor)).append(" ").append(params(p.type)).append(" ").append(string(p.headers.latin("Content-ID"))).append(" ").append(string(p.headers.latin("Content-Description"))).append(" ").append(string(p.encoding())).append(" ").append(p.size());
    if (p.is("message/rfc822") && !p.children.isEmpty()) out.append(" ").append(envelope(p.children.getFirst())).append(" ").append(structure(p.children.getFirst(), extended)).append(" ").append(p.lines());
    else if (p.major.equals("text")) out.append(" ").append(p.lines());
    if (extended) out.append(" ").append(string(p.headers.latin("Content-MD5"))).append(" ").append(disposition(p)).append(" ").append(language(p)).append(" ").append(string(p.headers.latin("Content-Location")));
    return out.append(")").toString();
  }
  private static String params(Params t) {
    var all = t.whole();
    if (t.value().toLowerCase().startsWith("text/") && all.keySet().stream().noneMatch("charset"::equalsIgnoreCase)) all.put("charset", "us-ascii");
    if (all.isEmpty()) return "NIL";
    return "(" + String.join(" ", all.entrySet().stream().map(e -> string(e.getKey()) + " " + string(e.getValue())).toList()) + ")";
  }
  private static String disposition(Part p) { var d = p.disposition(); return d == null ? "NIL" : "(" + string(d.value()) + " " + params(d) + ")"; }
  private static String language(Part p) {
    var l = p.headers.latin("Content-Language");
    if (l == null) return "NIL";
    var all = List.of(l.split("\\s*,\\s*"));
    return all.size() == 1 ? string(all.getFirst()) : "(" + String.join(" ", all.stream().map(Shape::string).toList()) + ")";
  }

  /** BODY à partir de BODYSTRUCTURE : la même chose, sans les champs ajoutés plus tard. */
  static String plain(String structure) {
    var at = new int[] {0};
    return plain(structure, at);
  }
  private static String plain(String s, int[] at) {
    // Une structure : « ( » morceaux… sous-type [ajouts] « ) » ou « ( » type, sous-type, … [ajouts] « ) ».
    var items = new java.util.ArrayList<String>();
    int children = 0;
    String major = null, minor = null;
    at[0]++;
    while (s.charAt(at[0]) != ')') {
      if (s.charAt(at[0]) == ' ') { at[0]++; continue; }
      boolean message = "\"message\"".equals(major) && "\"rfc822\"".equals(minor);
      if (s.charAt(at[0]) == '(' && (major == null || message && items.size() == 8)) { items.add(plain(s, at)); if (major == null) children++; continue; }
      var v = value(s, at);
      items.add(v);
      if (children == 0 && items.size() == 1) major = v; else if (children == 0 && items.size() == 2) minor = v; else if (children > 0 && major == null) major = "multipart";
    }
    at[0]++;
    if (children > 0) return "(" + String.join("", items.subList(0, children)) + " " + items.get(children) + ")";
    int keep = "\"text\"".equals(major) ? 8 : "\"message\"".equals(major) && "\"rfc822\"".equals(minor) && items.size() > 12 ? 10 : 7;
    return "(" + String.join(" ", items.subList(0, keep)) + ")";
  }
  /** Une valeur entière, parenthèses et littéraux compris. */
  private static String value(String s, int[] at) {
    int from = at[0], depth = 0;
    do {
      char c = s.charAt(at[0]);
      if (c == '(') { depth++; at[0]++; }
      else if (c == ')') { depth--; at[0]++; }
      else if (c == '"') { for (at[0]++; s.charAt(at[0]) != '"'; at[0]++) if (s.charAt(at[0]) == '\\') at[0]++; at[0]++; }
      else if (c == '{') { int end = s.indexOf('}', at[0]); at[0] = end + 3 + Integer.parseInt(s.substring(at[0] + 1, end)); }
      else if (c == ' ') at[0]++;
      else while (at[0] < s.length() && " ()".indexOf(s.charAt(at[0])) < 0) at[0]++;
    } while (depth > 0);
    return s.substring(from, at[0]);
  }
}
