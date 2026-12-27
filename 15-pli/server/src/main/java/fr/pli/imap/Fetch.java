package fr.pli.imap;

import fr.pli.imap.Command.Bad;
import fr.pli.imap.Command.Word;
import fr.pli.mime.Headers;
import fr.pli.mime.Part;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Ce qu'une commande FETCH demande de chaque message. */
final class Fetch {
  private static final Pattern BODY = Pattern.compile("(?i)BODY(\\.PEEK)?\\[(?:((?:[1-9]\\d{0,4}\\.)*[1-9]\\d{0,4})(?:\\.(?=[A-Z])|(?=])))?(HEADER\\.FIELDS\\.NOT|HEADER\\.FIELDS|HEADER|TEXT|MIME)?\\s*(\\([^)]*\\))?](?:<(\\d{1,10})\\.(\\d{1,10})>)?");
  record Section(String label, String path, String what, Set<String> fields, long from, long count) {}

  final Set<String> simple = new LinkedHashSet<>();
  final List<Section> sections = new ArrayList<>();
  boolean marksSeen;

  Fetch(Object items) {
    if (items instanceof List<?> l) { if (l.isEmpty()) throw new Bad("Rien à lire"); for (var o : l) add(((o instanceof Word w) ? w : bad()).text()); }
    else if (items instanceof Word w) switch (w.text().toUpperCase(Locale.ROOT)) {
      case "ALL" -> List.of("FLAGS", "INTERNALDATE", "RFC822.SIZE", "ENVELOPE").forEach(this::add);
      case "FAST" -> List.of("FLAGS", "INTERNALDATE", "RFC822.SIZE").forEach(this::add);
      case "FULL" -> List.of("FLAGS", "INTERNALDATE", "RFC822.SIZE", "ENVELOPE", "BODY").forEach(this::add);
      default -> add(w.text());
    } else bad();
  }
  private static Word bad() { throw new Bad("Demande mal écrite"); }

  private void add(String item) {
    var up = item.toUpperCase(Locale.ROOT);
    switch (up) {
      case "FLAGS", "INTERNALDATE", "RFC822.SIZE", "ENVELOPE", "BODY", "BODYSTRUCTURE", "UID" -> simple.add(up);
      case "RFC822" -> { sections.add(new Section("RFC822", "", "", Set.of(), -1, 0)); marksSeen = true; }
      case "RFC822.HEADER" -> sections.add(new Section("RFC822.HEADER", "", "HEADER", Set.of(), -1, 0));
      case "RFC822.TEXT" -> { sections.add(new Section("RFC822.TEXT", "", "TEXT", Set.of(), -1, 0)); marksSeen = true; }
      default -> {
        var m = BODY.matcher(item);
        if (!m.matches()) throw new Bad("Demande inconnue : " + item);
        String path = m.group(2) == null ? "" : m.group(2), what = m.group(3) == null ? "" : m.group(3).toUpperCase(Locale.ROOT), names = m.group(4);
        if (what.startsWith("HEADER.F") != (names != null) || what.equals("MIME") && path.isEmpty()) throw new Bad("Demande mal écrite : " + item);
        var fields = new LinkedHashSet<String>();
        if (names != null) for (var n : names.substring(1, names.length() - 1).trim().split("\\s+")) fields.add(n.replace("\"", "").toLowerCase(Locale.ROOT));
        if (m.group(1) == null) marksSeen = true;
        var label = "BODY[" + path + (path.isEmpty() || what.isEmpty() ? "" : ".") + what + (names == null ? "" : " " + names.toUpperCase(Locale.ROOT)) + "]";
        if (m.group(5) != null) { if (Long.parseLong(m.group(6)) == 0) throw new Bad("Longueur nulle"); label += "<" + m.group(5) + ">"; }
        sections.add(new Section(label, path, what, fields, m.group(5) == null ? -1 : Long.parseLong(m.group(5)), m.group(5) == null ? 0 : Long.parseLong(m.group(6))));
      }
    }
  }
  /** Tout ce qui est demandé se trouve dans les en-têtes : inutile de lire le message entier. */
  boolean headOnly() { return sections.stream().allMatch(s -> s.path.isEmpty() && s.what.startsWith("HEADER")); }

  /** null : ce morceau n'existe pas. */
  static byte[] read(Part root, Section s) {
    var full = section(root, s);
    if (full == null || s.from < 0) return full;
    int from = (int) Math.min(s.from, full.length);
    return java.util.Arrays.copyOfRange(full, from, (int) Math.min(full.length, from + s.count));
  }
  private static byte[] section(Part root, Section s) {
    var p = root;
    // Un message simple a un seul morceau, « 1 » : son corps.
    boolean message = true;
    if (!s.path.isEmpty()) for (var n : s.path.split("\\.")) {
      int i = Integer.parseInt(n);
      if (!message && p.is("message/rfc822") && !p.children.isEmpty()) { p = p.children.getFirst(); message = true; }
      if (p.major.equals("multipart") && i <= p.children.size()) { p = p.children.get(i - 1); message = false; }
      else if (i == 1 && message && !p.major.equals("multipart")) message = false;
      else return null;
    }
    var raw = root.raw;
    if (s.what.isEmpty()) return s.path.isEmpty() ? raw : java.util.Arrays.copyOfRange(raw, p.body, p.end);
    if (s.what.equals("MIME")) return java.util.Arrays.copyOfRange(raw, p.start, p.body);
    if (!s.path.isEmpty()) { if (!p.is("message/rfc822") || p.children.isEmpty()) return null; p = p.children.getFirst(); }
    if (s.what.equals("TEXT")) return java.util.Arrays.copyOfRange(raw, p.body, p.end);
    if (s.what.equals("HEADER")) return java.util.Arrays.copyOfRange(raw, p.start, p.body);
    var out = new ByteArrayOutputStream();
    for (Headers.Field f : p.headers.fields) if (s.fields.contains(f.name().toLowerCase(Locale.ROOT)) != s.what.endsWith("NOT")) out.write(raw, f.start(), f.end() - f.start());
    out.writeBytes("\r\n".getBytes(StandardCharsets.US_ASCII));
    return out.toByteArray();
  }
}
