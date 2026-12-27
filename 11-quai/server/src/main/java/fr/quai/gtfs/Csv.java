package fr.quai.gtfs;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/** Lit un fichier CSV ligne à ligne, sans créer de texte pour les colonnes qui ne servent pas. */
final class Csv {
  private static final int LONGEST = 1 << 20;
  private final Reader reader;
  private final char[] buffer = new char[1 << 16];
  private int position;
  private int limit;
  private char[] row = new char[1024];
  private int length;
  private int[] ends = new int[32];
  private int fields;
  private int line;
  private final Map<String, Integer> columns = new HashMap<>();

  Csv(InputStream in) throws IOException {
    reader = new InputStreamReader(in, StandardCharsets.UTF_8);
    if (next()) for (int i = 0; i < fields; i++) columns.putIfAbsent(get(i).replace("\uFEFF", "").strip(), i);
  }

  /** N° de la colonne, ou -1. */
  int column(String name) {
    return columns.getOrDefault(name, -1);
  }

  int line() {
    return line;
  }

  /** Valeur de la colonne, vide si elle manque. */
  String get(int column) {
    if (column < 0 || column >= fields) return "";
    int start = column == 0 ? 0 : ends[column - 1];
    return new String(row, start, ends[column] - start).strip();
  }

  /** Passe à la ligne suivante qui n'est pas vide. */
  boolean next() throws IOException {
    while (true) {
      length = 0;
      fields = 0;
      line++;
      boolean quoted = false;
      boolean any = false;
      while (true) {
        int c = read();
        if (c < 0) {
          if (!any) return false;
          end();
          break;
        }
        any = true;
        if (quoted) {
          if (c != '"') {
            if (c == '\n') line++;
            put((char) c);
          } else if (peek() == '"') put((char) read());
          else quoted = false;
        } else if (c == '"') quoted = true;
        else if (c == ',') end();
        else if (c == '\n') {
          end();
          break;
        } else if (c != '\r') put((char) c);
      }
      if (fields > 1 || length > 0) return true;
    }
  }

  private void put(char c) throws IOException {
    if (length == LONGEST) throw new GtfsException("Ligne " + line + " : plus d'un million de caractères. Un guillemet n'est sans doute pas refermé.");
    if (length == row.length) row = java.util.Arrays.copyOf(row, length * 2);
    row[length++] = c;
  }

  private void end() {
    if (fields == ends.length) ends = java.util.Arrays.copyOf(ends, fields * 2);
    ends[fields++] = length;
  }

  private int read() throws IOException {
    return fill() ? buffer[position++] : -1;
  }

  private int peek() throws IOException {
    return fill() ? buffer[position] : -1;
  }

  private boolean fill() throws IOException {
    if (position < limit) return true;
    position = 0;
    limit = reader.read(buffer);
    if (limit < 0) limit = 0;
    return limit > 0;
  }
}
