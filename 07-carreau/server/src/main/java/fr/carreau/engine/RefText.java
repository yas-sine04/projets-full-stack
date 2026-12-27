package fr.carreau.engine;

import java.util.Locale;
import java.util.Optional;

/** Référence telle qu'écrite dans une formule : « $ » fige la ligne ou la colonne lors d'une copie. */
record RefText(Ref ref, boolean fixedCol, boolean fixedRow) {
  static Optional<RefText> parse(String text) {
    int i = 0;
    boolean fixedCol = text.charAt(0) == '$';
    if (fixedCol) i++;
    int col = 0;
    for (; Character.isLetter(text.charAt(i)); i++) col = col * 26 + text.substring(i, i + 1).toUpperCase(Locale.ROOT).charAt(0) - 'A' + 1;
    boolean fixedRow = text.charAt(i) == '$';
    if (fixedRow) i++;
    int row = Integer.parseInt(text.substring(i));
    return Ref.inGrid(row - 1, col - 1) ? Optional.of(new RefText(new Ref(row - 1, col - 1), fixedCol, fixedRow)) : Optional.empty();
  }

  RefText at(int row, int col) {
    return new RefText(new Ref(row, col), fixedCol, fixedRow);
  }

  @Override
  public String toString() {
    return (fixedCol ? "$" : "") + Ref.columnName(ref.col()) + (fixedRow ? "$" : "") + (ref.row() + 1);
  }
}
