package fr.pli.mime;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Les en-têtes d'un message, dans l'ordre et sans rien perdre : une signature porte sur leurs octets exacts. */
public final class Headers {
  /** De start à end, fin de ligne comprise ; la valeur commence à value, juste après les deux-points. */
  public record Field(String name, int start, int value, int end) {}

  final byte[] raw;
  public final List<Field> fields = new ArrayList<>();
  /** Premier octet après la ligne vide. */
  public final int end;

  public Headers(byte[] raw, int start, int limit) {
    this.raw = raw;
    int at = start;
    while (at < limit) {
      int line = lineEnd(raw, at, limit);
      if (blank(raw, at, line)) { at = line; break; }
      int stop = line;
      while (stop < limit && (raw[stop] == ' ' || raw[stop] == '\t')) stop = lineEnd(raw, stop, limit);
      int colon = at;
      while (colon < line && raw[colon] != ':') colon++;
      if (colon < line) {
        int nameEnd = colon;
        while (nameEnd > at && (raw[nameEnd - 1] == ' ' || raw[nameEnd - 1] == '\t')) nameEnd--;
        fields.add(new Field(new String(raw, at, nameEnd - at, StandardCharsets.ISO_8859_1), at, colon + 1, stop));
      }
      at = stop;
    }
    end = at;
  }

  static int lineEnd(byte[] b, int from, int limit) {
    while (from < limit && b[from] != '\n') from++;
    return Math.min(from + 1, limit);
  }
  static boolean blank(byte[] b, int from, int to) { return from == to || b[from] == '\n' || b[from] == '\r' && from + 1 < to && b[from + 1] == '\n'; }

  /** Valeur dépliée, octets repris tels quels (un octet, un caractère). */
  public String latin(Field f) {
    var out = new StringBuilder(f.end - f.value);
    for (int i = f.value; i < f.end; i++) if (raw[i] != '\r' && raw[i] != '\n') out.append((char) (raw[i] & 0xff));
    return out.toString().strip();
  }
  public String latin(String name) {
    for (var f : fields) if (f.name.equalsIgnoreCase(name)) return latin(f);
    return null;
  }

  /** Valeur dépliée. Les octets hors ASCII sont lus en UTF-8 s'ils en sont, en Windows-1252 sinon. */
  public String get(String name) { var v = latin(name); return v == null ? null : fromBytes(v); }
  public List<String> all(String name) { return fields.stream().filter(f -> f.name.equalsIgnoreCase(name)).map(f -> fromBytes(latin(f))).toList(); }

  static String fromBytes(String latin) {
    for (int i = 0; i < latin.length(); i++) if (latin.charAt(i) > 127) return guess(latin.getBytes(StandardCharsets.ISO_8859_1));
    return latin;
  }
  static String guess(byte[] bytes) {
    try {
      return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
    } catch (CharacterCodingException e) {
      return new String(bytes, Charset.forName("windows-1252"));
    }
  }
}
