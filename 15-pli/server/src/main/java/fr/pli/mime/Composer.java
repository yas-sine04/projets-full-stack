package fr.pli.mime;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;

/** Écrit un message. */
public final class Composer {
  public record File(String name, String type, byte[] data) {}
  private static final SecureRandom RANDOM = new SecureRandom();

  private final StringBuilder head = new StringBuilder();
  private final List<File> files = new ArrayList<>();
  private String text = "";

  public static String token() { var b = new byte[12]; RANDOM.nextBytes(b); return HexFormat.of().formatHex(b); }
  public static String newId(String domain) { return token() + "@" + domain; }

  public Composer date(Instant t) { return header("Date", Dates.header(t)); }
  public Composer header(String name, String value) {
    // Un retour à la ligne glissé dans un champ ajouterait des en-têtes : seuls nos propres plis passent.
    if (value != null && !value.isBlank()) head.append(name).append(": ").append(value.replaceAll("\\r?\\n(?! )|\\r(?!\\n)", " ")).append("\r\n");
    return this;
  }
  public Composer addresses(String name, List<Address> list) { return header(name, String.join(",\r\n ", list.stream().map(Address::header).toList())); }
  public Composer subject(String s) { return header("Subject", Words.encode(s.strip())); }
  public Composer ids(String name, List<String> ids) { return header(name, String.join("\r\n ", ids.stream().map(i -> "<" + i + ">").toList())); }
  public Composer text(String t) { text = t; return this; }
  public Composer file(File f) { files.add(f); return this; }

  public byte[] build() {
    var out = new ByteArrayOutputStream();
    head.append("MIME-Version: 1.0\r\n");
    var body = "Content-Type: text/plain; charset=utf-8\r\nContent-Transfer-Encoding: quoted-printable\r\n\r\n" + Coding.toQuotedPrintable(text) + "\r\n";
    if (files.isEmpty()) return head.append(body).toString().getBytes(StandardCharsets.UTF_8);
    var mark = "=_" + token();
    out.writeBytes(head.append("Content-Type: multipart/mixed; boundary=\"").append(mark).append("\"\r\n\r\n--").append(mark).append("\r\n").append(body).toString().getBytes(StandardCharsets.UTF_8));
    for (var f : files) {
      var type = f.type.matches("[\\w.+-]+/[\\w.+-]+") && !f.type.startsWith("multipart/") && !f.type.startsWith("message/") ? f.type : "application/octet-stream";
      out.writeBytes(("--" + mark + "\r\nContent-Type: " + type + "\r\nContent-Disposition: attachment;\r\n " + filename(f.name) + "\r\nContent-Transfer-Encoding: base64\r\n\r\n").getBytes(StandardCharsets.UTF_8));
      out.writeBytes(Base64.getMimeEncoder().encode(f.data));
      out.writeBytes("\r\n".getBytes(StandardCharsets.UTF_8));
    }
    out.writeBytes(("--" + mark + "--\r\n").getBytes(StandardCharsets.UTF_8));
    return out.toByteArray();
  }

  /** RFC 2231, en morceaux pour que la ligne reste courte. */
  public static String filename(String name) {
    if (name.matches("[\\w .,()+-]{1,60}")) return "filename=\"" + name + "\"";
    var coded = new StringBuilder("utf-8''");
    var out = new ArrayList<String>();
    for (byte b : name.getBytes(StandardCharsets.UTF_8)) {
      int c = b & 0xff;
      coded.append(c < 128 && (Character.isLetterOrDigit(c) || "-._~".indexOf(c) >= 0) ? Character.toString(c) : String.format("%%%02X", c));
      if (coded.length() > 55) { out.add(coded.toString()); coded.setLength(0); }
    }
    if (!coded.isEmpty()) out.add(coded.toString());
    if (out.size() == 1) return "filename*=" + out.getFirst();
    var lines = new ArrayList<String>();
    for (int i = 0; i < out.size(); i++) lines.add("filename*" + i + "*=" + out.get(i));
    return String.join(";\r\n ", lines);
  }
}
