package fr.carreau.engine;

/** Position d'une cellule, comptée depuis zéro. */
public record Ref(int row, int col) implements Comparable<Ref> {
  public static final int ROWS = 2_000;
  public static final int COLS = 52;

  public static boolean inGrid(int row, int col) {
    return row >= 0 && row < ROWS && col >= 0 && col < COLS;
  }

  /** « A », « Z », « AA »… */
  public static String columnName(int col) {
    var name = new StringBuilder();
    for (int c = col; c >= 0; c = c / 26 - 1) name.insert(0, (char) ('A' + c % 26));
    return name.toString();
  }

  @Override
  public String toString() {
    return columnName(col) + (row + 1);
  }

  @Override
  public int compareTo(Ref other) {
    return row != other.row ? Integer.compare(row, other.row) : Integer.compare(col, other.col);
  }
}
