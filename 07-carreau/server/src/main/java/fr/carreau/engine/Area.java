package fr.carreau.engine;

/** Rectangle de cellules, bornes comprises et ordonnées. */
public record Area(int top, int left, int bottom, int right) {
  static Area of(Ref a, Ref b) {
    return new Area(Math.min(a.row(), b.row()), Math.min(a.col(), b.col()), Math.max(a.row(), b.row()), Math.max(a.col(), b.col()));
  }

  boolean contains(Ref ref) {
    return ref.row() >= top && ref.row() <= bottom && ref.col() >= left && ref.col() <= right;
  }

  int rows() {
    return bottom - top + 1;
  }

  int cols() {
    return right - left + 1;
  }

  int size() {
    return rows() * cols();
  }
}
