package fr.silo.s3;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import fr.silo.core.Refused;

/** Écriture des adresses selon les règles strictes d'Amazon, dont dépendent les signatures. */
public final class Uri {
  private Uri() {}

  public static String encode(String text, boolean keepSlash) {
    StringBuilder out = new StringBuilder(text.length() + 16);
    for (byte b : text.getBytes(StandardCharsets.UTF_8)) {
      char c = (char) (b & 255);
      if (c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '-' || c == '_' || c == '.' || c == '~' || c == '/' && keepSlash) out.append(c);
      else out.append('%').append(Character.toUpperCase(Character.forDigit(c >> 4, 16))).append(Character.toUpperCase(Character.forDigit(c & 15, 16)));
    }
    return out.toString();
  }

  public static String decode(String text, boolean plusIsSpace) {
    ByteArrayOutputStream out = new ByteArrayOutputStream(text.length());
    byte[] raw = text.getBytes(StandardCharsets.UTF_8);
    for (int i = 0; i < raw.length; i++) {
      if (raw[i] == '%') {
        int a = i + 2 < raw.length ? Character.digit(raw[i + 1], 16) : -1, b = i + 2 < raw.length ? Character.digit(raw[i + 2], 16) : -1;
        if (a < 0 || b < 0) throw new Refused(400, "InvalidURI", "Cette adresse est mal écrite.");
        out.write(a << 4 | b);
        i += 2;
      } else out.write(raw[i] == '+' && plusIsSpace ? ' ' : raw[i]);
    }
    try {
      return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(out.toByteArray())).toString();
    } catch (CharacterCodingException e) {
      throw new Refused(400, "InvalidURI", "Cette adresse n'est pas en UTF-8.");
    }
  }

  /** Paramètres d'une adresse ; un paramètre répété garde sa première valeur. */
  static Map<String, String> query(String raw) {
    Map<String, String> query = new TreeMap<>();
    if (raw == null || raw.isEmpty()) return query;
    for (String pair : raw.split("&")) {
      if (pair.isEmpty()) continue;
      int cut = pair.indexOf('=');
      query.putIfAbsent(decode(cut < 0 ? pair : pair.substring(0, cut), true), cut < 0 ? "" : decode(pair.substring(cut + 1), true));
    }
    return query;
  }

  static String canonical(Map<String, String> query, String except) {
    return query.entrySet().stream().filter(e -> !e.getKey().equals(except)).map(e -> List.of(encode(e.getKey(), false), encode(e.getValue(), false)))
        .sorted((a, b) -> a.get(0).equals(b.get(0)) ? a.get(1).compareTo(b.get(1)) : a.get(0).compareTo(b.get(0))).map(p -> p.get(0) + "=" + p.get(1)).collect(java.util.stream.Collectors.joining("&"));
  }
}
