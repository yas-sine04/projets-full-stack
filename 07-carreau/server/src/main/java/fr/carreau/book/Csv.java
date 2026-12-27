package fr.carreau.book;

import fr.carreau.engine.Ref;
import fr.carreau.engine.Sheet;

/** Export au format attendu par les tableurs réglés en français : point-virgule, et marque d'encodage en tête. */
final class Csv {
  private Csv() {}

  static String write(Sheet sheet) {
    int rows = 0;
    int cols = 0;
    for (var ref : sheet.inputs().keySet()) {
      rows = Math.max(rows, ref.row() + 1);
      cols = Math.max(cols, ref.col() + 1);
    }
    var out = new StringBuilder("\ufeff");
    for (int r = 0; r < rows; r++) {
      for (int c = 0; c < cols; c++) out.append(c > 0 ? ";" : "").append(field(sheet.view(new Ref(r, c))));
      out.append("\r\n");
    }
    return out.toString();
  }

  private static String field(Sheet.View view) {
    var text = view.text();
    // Un texte comme « =CMD(…) » serait exécuté par le tableur qui ouvre le fichier : l'apostrophe le neutralise.
    if (view.kind() == Sheet.Kind.TEXT && !text.isEmpty() && "=+-@\t\r".indexOf(text.charAt(0)) >= 0) text = "'" + text;
    return text.chars().anyMatch(ch -> ch == ';' || ch == '"' || ch == '\n' || ch == '\r') ? '"' + text.replace("\"", "\"\"") + '"' : text;
  }
}
