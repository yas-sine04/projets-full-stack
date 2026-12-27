package fr.pli.mime;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Un morceau de message : le message lui-même, ou ce qu'il contient. Ne copie jamais les octets, garde seulement leurs places. */
public final class Part {
  /** Au-delà, un message est piégé : on cesse de descendre. */
  private static final int DEPTH = 50, PARTS = 2000;

  /** Ce que vaut un morceau qui ne dit rien. */
  private static final String PLAIN = "text/plain; charset=us-ascii";

  public final byte[] raw;
  public final Headers headers;
  public final int start, body, end;
  public final Params type;
  public final String major, minor;
  public final List<Part> children = new ArrayList<>();
  /** « 1.2 » : le numéro donné par IMAP. Vide pour le message lui-même. */
  public final String number;

  public static Part parse(byte[] raw) { return new Part(raw, 0, raw.length, "", PLAIN, 0, new int[1]); }

  private Part(byte[] raw, int start, int end, String number, String fallback, int depth, int[] count) {
    this.raw = raw;
    this.start = start;
    this.end = end;
    this.number = number;
    count[0]++;
    headers = new Headers(raw, start, end);
    body = headers.end;
    var declared = headers.latin("Content-Type");
    var parsed = Params.parse(declared == null ? fallback : declared);
    int slash = parsed.value().indexOf('/');
    if (slash <= 0 || slash == parsed.value().length() - 1) { parsed = Params.parse(fallback); slash = parsed.value().indexOf('/'); }
    type = parsed;
    major = type.value().substring(0, slash).strip().toLowerCase(Locale.ROOT);
    minor = type.value().substring(slash + 1).strip().toLowerCase(Locale.ROOT);
    if (depth >= DEPTH) return;
    if (major.equals("multipart")) {
      var boundary = type.get("boundary");
      if (boundary != null && !boundary.isEmpty()) split(boundary.stripTrailing(), depth, count);
    } else if (is("message/rfc822") && encoding().matches("7bit|8bit|binary")) {
      children.add(new Part(raw, body, end, number, PLAIN, depth + 1, count));
    }
  }

  private void split(String boundary, int depth, int[] count) {
    var mark = ("--" + boundary).getBytes(StandardCharsets.ISO_8859_1);
    int from = -1;
    var inside = minor.equals("digest") ? "message/rfc822" : PLAIN;
    for (int at = body; at < end; ) {
      int next = Headers.lineEnd(raw, at, end);
      if (starts(mark, at, next)) {
        if (from >= 0) add(from, at, inside, depth, count);
        int after = at + mark.length;
        if (after + 1 < next && raw[after] == '-' && raw[after + 1] == '-') return;
        from = next;
        if (count[0] >= PARTS) return;
      }
      at = next;
    }
    if (from >= 0) add(from, end, inside, depth, count);
  }
  private void add(int from, int to, String inside, int depth, int[] count) {
    // La fin de ligne avant la séparation lui appartient.
    if (to < end) { if (to > from && raw[to - 1] == '\n') to--; if (to > from && raw[to - 1] == '\r') to--; }
    children.add(new Part(raw, from, Math.max(from, to), (number.isEmpty() ? "" : number + ".") + (children.size() + 1), inside, depth + 1, count));
  }
  private boolean starts(byte[] mark, int at, int limit) {
    if (at + mark.length > limit) return false;
    for (int i = 0; i < mark.length; i++) if (raw[at + i] != mark[i]) return false;
    // « --abc » ne doit pas être pris pour « --abcd », la séparation d'un morceau plus profond.
    for (int i = at + mark.length; i < limit; i++) {
      byte c = raw[i];
      if (c == '-' && i == at + mark.length && i + 1 < limit && raw[i + 1] == '-') return true;
      if (c != ' ' && c != '\t' && c != '\r' && c != '\n') return false;
    }
    return true;
  }

  public boolean is(String t) { return t.equals(major + "/" + minor); }
  public String encoding() { var e = headers.latin("Content-Transfer-Encoding"); return e == null ? "7bit" : Params.parse(e).value().toLowerCase(Locale.ROOT); }
  public byte[] content() { return Coding.decode(raw, body, end, encoding()); }
  public String text() { return Coding.text(content(), type.get("charset")); }
  public int size() { return end - body; }
  public int lines() { int n = 0; for (int i = body; i < end; i++) if (raw[i] == '\n') n++; return n; }
  public Params disposition() { var d = headers.latin("Content-Disposition"); return d == null ? null : Params.parse(d); }
  public String contentId() { var id = headers.get("Content-ID"); return id == null ? null : id.replaceAll("^\\s*<|>\\s*$", ""); }

  public String filename() {
    var d = disposition();
    var name = d == null ? null : d.get("filename");
    if (name == null) name = type.get("name");
    if (name == null || name.isBlank()) return null;
    name = name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1).replaceAll("\\p{Cntrl}|[\\u202a-\\u202e\\u2066-\\u2069]", "").strip();
    return name.isEmpty() ? null : name.length() > 200 ? name.substring(name.length() - 200) : name;
  }
  public boolean attachment() {
    var d = disposition();
    if (d != null && d.value().equalsIgnoreCase("attachment")) return true;
    return !major.equals("multipart") && !(major.equals("text") && (minor.equals("plain") || minor.equals("html")) && filename() == null);
  }

  public Part find(String number) {
    if (this.number.equals(number)) return this;
    for (var c : children) { var f = c.find(number); if (f != null) return f; }
    return null;
  }
}
