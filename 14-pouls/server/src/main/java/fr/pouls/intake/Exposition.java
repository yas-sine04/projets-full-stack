package fr.pouls.intake;

import fr.pouls.store.Labels;
import fr.pouls.store.Store.Point;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Lit le format texte de Prometheus, et ce qu'OpenMetrics y ajoute : {@code requetes_total{route="/"} 12 1700000000000}. */
public final class Exposition {
  public record Meta(String type, String help) {}
  public record Content(List<Point> points, Map<String, Meta> metas) {}

  public static final class Unreadable extends RuntimeException {
    Unreadable(int line, String message) { super("Ligne " + line + " : " + message, null, false, false); }
  }

  /** extra : étiquettes ajoutées à chaque mesure ; celles de même nom déjà présentes deviennent exported_…, comme chez Prometheus. */
  public static Content parse(String text, long now, boolean openMetrics, Map<String, String> extra) {
    var points = new ArrayList<Point>();
    var types = new HashMap<String, String>();
    var helps = new HashMap<String, String>();
    int number = 0;
    for (var line : (Iterable<String>) text.lines()::iterator) {
      number++;
      line = line.strip();
      if (line.isEmpty()) continue;
      if (line.charAt(0) == '#') {
        if (line.equals("# EOF")) break;
        var words = line.split("\\s+", 4);
        if (words.length == 4 && words[1].equals("TYPE")) types.put(words[2], words[3]);
        else if (words.length == 4 && words[1].equals("HELP")) helps.put(words[2], words[3].replace("\\n", "\n").replace("\\\\", "\\"));
        continue;
      }
      points.add(point(line, number, now, openMetrics, extra));
    }
    var metas = new HashMap<String, Meta>();
    types.forEach((name, type) -> {
      // OpenMetrics nomme la famille sans _total.
      var full = openMetrics && type.equals("counter") && !name.endsWith("_total") ? name + "_total" : name;
      metas.put(full, new Meta(type, helps.getOrDefault(name, "")));
    });
    return new Content(points, metas);
  }

  private static Point point(String line, int number, long now, boolean openMetrics, Map<String, String> extra) {
    var labels = new TreeMap<String, String>();
    int i = 0, n = line.length();
    while (i < n && line.charAt(i) != '{' && !Character.isWhitespace(line.charAt(i))) i++;
    if (i > 0) labels.put(Labels.NAME, line.substring(0, i));
    while (i < n && Character.isWhitespace(line.charAt(i))) i++;
    if (i < n && line.charAt(i) == '{') {
      i++;
      while (true) {
        while (i < n && (Character.isWhitespace(line.charAt(i)) || line.charAt(i) == ',')) i++;
        if (i >= n) throw new Unreadable(number, "accolade jamais refermée");
        if (line.charAt(i) == '}') { i++; break; }
        var value = new StringBuilder();
        String name;
        if (line.charAt(i) == '"') {
          i = quoted(line, i, value, number);
          name = value.toString();
          if (i < n && (line.charAt(i) == ',' || line.charAt(i) == '}')) { labels.put(Labels.NAME, name); continue; }
          value.setLength(0);
        } else {
          int start = i;
          while (i < n && line.charAt(i) != '=' && line.charAt(i) != '}') i++;
          name = line.substring(start, i).strip();
        }
        while (i < n && Character.isWhitespace(line.charAt(i))) i++;
        if (i + 1 >= n || line.charAt(i) != '=') throw new Unreadable(number, "« = » attendu après l'étiquette " + name);
        i++;
        while (i < n && Character.isWhitespace(line.charAt(i))) i++;
        if (i >= n || line.charAt(i) != '"' || name.isEmpty()) throw new Unreadable(number, "étiquette mal écrite");
        i = quoted(line, i, value, number);
        if (labels.put(name, value.toString()) != null) throw new Unreadable(number, "étiquette « " + name + " » en double");
      }
    }
    if (labels.getOrDefault(Labels.NAME, "").isEmpty()) throw new Unreadable(number, "nom de mesure manquant");
    var rest = line.substring(i);
    int exemplar = openMetrics ? rest.indexOf(" # ") : -1;
    var words = (exemplar >= 0 ? rest.substring(0, exemplar) : rest).strip().split("\\s+");
    if (words[0].isEmpty() || words.length > 2) throw new Unreadable(number, "une valeur est attendue, puis éventuellement une heure");
    double value;
    long time = now;
    try {
      value = value(words[0]);
      if (words.length == 2) time = openMetrics ? Math.round(Double.parseDouble(words[1]) * 1000) : Long.parseLong(words[1]);
    } catch (NumberFormatException e) {
      throw new Unreadable(number, "nombre illisible");
    }
    extra.forEach((k, v) -> {
      var own = labels.put(k, v);
      if (own != null && !own.isEmpty()) labels.put("exported_" + k, own);
    });
    return new Point(Labels.of(labels), time, value);
  }

  private static int quoted(String line, int i, StringBuilder into, int number) {
    for (i++; i < line.length(); i++) {
      char c = line.charAt(i);
      if (c == '"') return i + 1;
      if (c == '\\' && i + 1 < line.length()) { char e = line.charAt(++i); into.append(e == 'n' ? '\n' : e); } else into.append(c);
    }
    throw new Unreadable(number, "guillemet jamais refermé");
  }

  static double value(String text) {
    return switch (text.toLowerCase()) {
      case "+inf", "inf" -> Double.POSITIVE_INFINITY;
      case "-inf" -> Double.NEGATIVE_INFINITY;
      case "nan" -> Double.NaN;
      default -> { if (text.matches(".*[dDfFxXpP].*")) throw new NumberFormatException(); yield Double.parseDouble(text); }
    };
  }

  private Exposition() {}
}
