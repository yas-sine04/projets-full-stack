package fr.pli.mime;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

public final class Dates {
  private Dates() {}
  private static final List<String> MONTHS = List.of("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec");
  private static final Pattern DATE = Pattern.compile("(\\d{1,2})[\\s-]+([A-Za-z]{3})[a-z]*[\\s-]+(\\d{2,4})\\s+(\\d{1,2}):(\\d{2})(?::(\\d{2}))?\\s*([+-]\\d{4}|[A-Za-z]+)?");
  private static final DateTimeFormatter HEADER = DateTimeFormatter.ofPattern("EEE, d MMM yyyy HH:mm:ss Z", Locale.ENGLISH), IMAP = DateTimeFormatter.ofPattern("dd-MMM-yyyy HH:mm:ss Z", Locale.ENGLISH);

  public static String header(Instant t) { return HEADER.format(t.atZone(ZoneId.systemDefault())); }
  public static String imap(Instant t) { return IMAP.format(t.atOffset(ZoneOffset.UTC)); }

  /** Avec le décalage écrit par l'expéditeur : la recherche par jour d'IMAP porte sur sa date à lui. */
  public static OffsetDateTime parse(String s) {
    if (s == null) return null;
    var m = DATE.matcher(s.replaceAll("\\([^)]*\\)", " "));
    if (!m.find()) return null;
    int month = MONTHS.indexOf(m.group(2).toLowerCase()) + 1, year = Integer.parseInt(m.group(3));
    if (month == 0) return null;
    if (m.group(3).length() <= 3) year += year < 50 ? 2000 : 1900;
    try {
      return OffsetDateTime.of(year, month, Integer.parseInt(m.group(1)), Integer.parseInt(m.group(4)), Integer.parseInt(m.group(5)), m.group(6) == null ? 0 : Math.min(59, Integer.parseInt(m.group(6))), 0, zone(m.group(7)));
    } catch (DateTimeException e) {
      return null;
    }
  }
  private static ZoneOffset zone(String z) {
    if (z == null) return ZoneOffset.UTC;
    if (z.matches("[+-]\\d{4}")) { int n = Integer.parseInt(z.substring(1)), sign = z.charAt(0) == '-' ? -1 : 1; return ZoneOffset.ofHoursMinutes(sign * (n / 100), sign * (n % 100)); }
    return ZoneOffset.ofHours(switch (z.toUpperCase()) { case "EST", "CDT" -> -5; case "EDT" -> -4; case "CST", "MDT" -> -6; case "MST", "PDT" -> -7; case "PST" -> -8; default -> 0; });
  }
}
