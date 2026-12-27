package fr.pli.mime;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/** Encodages de transport, lus avec indulgence : un message abîmé doit rester lisible. */
public final class Coding {
  private Coding() {}

  public static byte[] decode(byte[] raw, int from, int to, String encoding) {
    var part = java.util.Arrays.copyOfRange(raw, from, to);
    return switch (encoding) { case "base64" -> base64(part); case "quoted-printable" -> quotedPrintable(part, true); default -> part; };
  }

  static byte[] base64(byte[] in) {
    var out = new ByteArrayOutputStream(in.length * 3 / 4);
    int bits = 0, n = 0;
    for (byte b : in) {
      int v = b >= 'A' && b <= 'Z' ? b - 'A' : b >= 'a' && b <= 'z' ? b - 'a' + 26 : b >= '0' && b <= '9' ? b - '0' + 52 : b == '+' || b == '-' ? 62 : b == '/' || b == '_' ? 63 : -1;
      if (v < 0) { if (b == '=') { bits = 0; n = 0; } continue; }
      bits = bits << 6 | v;
      if ((n += 6) >= 8) { n -= 8; out.write(bits >> n); }
    }
    return out.toByteArray();
  }

  static byte[] quotedPrintable(byte[] in, boolean lines) {
    var out = new ByteArrayOutputStream(in.length);
    for (int i = 0; i < in.length; i++) {
      if (lines && (in[i] == ' ' || in[i] == '\t')) {
        int j = i;
        while (j < in.length && (in[j] == ' ' || in[j] == '\t')) j++;
        // Des blancs en fin de ligne ont été ajoutés en route.
        if (j == in.length || in[j] == '\n' || in[j] == '\r') { i = j - 1; continue; }
      }
      if (in[i] != '=') { out.write(in[i]); continue; }
      int a = i + 1 < in.length ? Character.digit(in[i + 1], 16) : -1, b = i + 2 < in.length ? Character.digit(in[i + 2], 16) : -1;
      if (a >= 0 && b >= 0) { out.write(a << 4 | b); i += 2; continue; }
      int j = i + 1;
      while (j < in.length && (in[j] == ' ' || in[j] == '\t')) j++;
      if (j < in.length && in[j] == '\r') j++;
      if (j < in.length && in[j] == '\n') i = j; else if (j >= in.length) i = j; else out.write('=');
    }
    return out.toByteArray();
  }

  /** Le texte dans le jeu annoncé ; à défaut, le plus vraisemblable. */
  static String text(byte[] bytes, String charset) {
    var known = Words.charset(charset);
    // Beaucoup de messages annoncent « us-ascii » ou rien, et contiennent de l'UTF-8.
    return known == null || known.name().equals("windows-1252") && !"iso-8859-1".equalsIgnoreCase(charset) && !"windows-1252".equalsIgnoreCase(charset) ? Headers.guess(bytes) : new String(bytes, known);
  }

  /** Texte UTF-8 en quoted-printable, lignes de 76 caractères au plus. */
  static String toQuotedPrintable(String text) {
    var out = new StringBuilder();
    for (var line : text.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1)) {
      int width = 0;
      var bytes = line.getBytes(StandardCharsets.UTF_8);
      for (int i = 0; i < bytes.length; i++) {
        int c = bytes[i] & 0xff;
        boolean plain = c > 32 && c < 127 && c != '=' || (c == ' ' || c == '\t') && i < bytes.length - 1;
        // « From » ou un point seul en début de ligne sont parfois abîmés en route.
        if (width == 0 && (c == '.' || c == 'F')) plain = false;
        var s = plain ? Character.toString(c) : String.format("=%02X", c);
        if (width + s.length() > 75) { out.append("=\r\n"); width = 0; }
        out.append(s);
        width += s.length();
      }
      out.append("\r\n");
    }
    out.setLength(out.length() - 2);
    return out.toString();
  }
}
