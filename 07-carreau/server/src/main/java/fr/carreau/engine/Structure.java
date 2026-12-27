package fr.carreau.engine;

/** Insertion ou suppression de lignes ou de colonnes entières. */
public record Structure(Axis axis, boolean insert, int index, int count) {
  public enum Axis {
    ROW,
    COL
  }

  public Structure {
    int size = axis == Axis.ROW ? Ref.ROWS : Ref.COLS;
    if (index < 0 || count < 1 || index + count > size) throw new IllegalArgumentException("Hors de la feuille");
  }

  public Structure inverse() {
    return new Structure(axis, !insert, index, count);
  }

  /** Nouvelle position d'une ligne ou colonne, ou -1 si elle a disparu ou sort de la feuille. */
  int move(int position) {
    if (position < index) return position;
    if (insert) return position + count < size() ? position + count : -1;
    return position < index + count ? -1 : position - count;
  }

  int size() {
    return axis == Axis.ROW ? Ref.ROWS : Ref.COLS;
  }

  /** Nouvelle position d'une cellule, ou null si elle a disparu. */
  public Ref move(Ref ref) {
    int to = move(axis == Axis.ROW ? ref.row() : ref.col());
    if (to < 0) return null;
    return axis == Axis.ROW ? new Ref(to, ref.col()) : new Ref(ref.row(), to);
  }

  /** Bornes d'une plage après le changement, ou null si elle est entièrement supprimée. Insérer au milieu l'agrandit. */
  int[] moveRange(int low, int high) {
    int from = move(low);
    int to = move(high);
    if (insert) return from < 0 ? null : new int[] {from, to < 0 ? size() - 1 : to};
    if (from < 0) from = index;
    if (to < 0) to = index - 1;
    return from > to ? null : new int[] {from, to};
  }
}
