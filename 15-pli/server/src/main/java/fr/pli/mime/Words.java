package fr.pli.mime;

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.regex.Pattern;

/** Mots encodés des en-têtes (RFC 2047) : =?utf-8?Q?caf=C3=A9?= */
public final class Words {
  private Words() {}
  private static final Pattern WORD = Pattern.compile("=\\?([^?\\s*]+)(?:\\*[^?\\s]*)?\\?([bBqQ])\\?([^?]*)\\?=");

  public static String decode(String s) {
    if (s == null || !s.contains("=?")) return s;
    var out = new StringBuilder();
    var pending = new ByteArrayOutputStream();
    String charset = null;
    int at = 0;
    var m = WORD.matcher(s);
    while (m.find()) {
      var between = s.substring(at, m.start());
      // Les blancs entre deux mots encodés ne comptent pas ; un caractère peut être coupé entre deux mots du même jeu.
      if (!between.isBlank() || at == 0) { flush(out, pending, charset); out.append(between); }
      if (!m.group(1).equalsIgnoreCase(charset)) flush(out, pending, charset);
      charset = m.group(1);
      pending.writeBytes(m.group(2).equalsIgnoreCase("b") ? Coding.base64(m.group(3).getBytes(StandardCharsets.ISO_8859_1)) : q(m.group(3)));
      at = m.end();
    }
    flush(out, pending, charset);
    return out.append(s.substring(at)).toString();
  }
  private static void flush(StringBuilder out, ByteArrayOutputStream bytes, String charset) {
    if (bytes.size() > 0) out.append(Coding.text(bytes.toByteArray(), charset));
    bytes.reset();
  }
  private static byte[] q(String s) { return Coding.quotedPrintable(s.replace('_', ' ').getBytes(StandardCharsets.ISO_8859_1), false); }

  /** Encode ce qui n'est pas de l'ASCII. Aucune ligne ne dépasse 76 caractères, même la première, derrière « Subject: ». */
  public static String encode(String s) {
    s = s.replaceAll("[\\r\\n\\t]+", " ").replaceAll("[\\x00-\\x1f\\x7f]", "");
    if (s.chars().allMatch(c -> c < 127) && !s.contains("=?")) return s;
    var out = new StringBuilder();
    var part = new StringBuilder();
    for (int i = 0; i < s.length(); ) {
      int c = s.codePointAt(i);
      if (part.toString().getBytes(StandardCharsets.UTF_8).length + Character.toString(c).getBytes(StandardCharsets.UTF_8).length > (out.isEmpty() ? 36 : 45)) { word(out, part); }
      part.appendCodePoint(c);
      i += Character.charCount(c);
    }
    word(out, part);
    return out.toString();
  }
  private static void word(StringBuilder out, StringBuilder part) {
    if (part.isEmpty()) return;
    if (!out.isEmpty()) out.append("\r\n ");
    out.append("=?UTF-8?B?").append(Base64.getEncoder().encodeToString(part.toString().getBytes(StandardCharsets.UTF_8))).append("?=");
    part.setLength(0);
  }

  static Charset charset(String name) {
    if (name != null) try {
      var n = name.strip().toLowerCase();
      // Ce que déclarent les logiciels, et ce que les gens ont vraiment écrit.
      return Charset.forName(switch (n) { case "iso-8859-1", "latin1", "us-ascii", "ascii" -> "windows-1252"; case "gb2312", "gbk" -> "GB18030"; case "ks_c_5601-1987" -> "MS949"; default -> n; });
    } catch (IllegalArgumentException e) { /* inconnu */ }
    return null;
  }
}
