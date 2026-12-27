package fr.roque.chess;

/** Les cases atteintes par chaque pièce, calculées une fois. Case 0 = a1, 7 = h1, 63 = h8. */
final class Attacks {
  static final long[] KNIGHT = new long[64], KING = new long[64];
  static final long[][] PAWN = new long[2][64], BETWEEN = new long[64][64], LINE = new long[64][64];
  private static final long[] ROOK_MASK = new long[64], BISHOP_MASK = new long[64], ROOK_MAGIC = new long[64], BISHOP_MAGIC = new long[64];
  private static final int[] ROOK_SHIFT = new int[64], BISHOP_SHIFT = new int[64];
  private static final long[][] ROOK = new long[64][], BISHOP = new long[64][];
  private static final int[][] STRAIGHT = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}}, DIAGONAL = {{1, 1}, {1, -1}, {-1, 1}, {-1, -1}};
  private static long seed = 0x9E3779B97F4A7C15L;

  static {
    int[][] jumps = {{1, 2}, {2, 1}, {2, -1}, {1, -2}, {-1, -2}, {-2, -1}, {-2, 1}, {-1, 2}};
    for (int s = 0; s < 64; s++) {
      for (var j : jumps) KNIGHT[s] |= at(s, j);
      for (var d : STRAIGHT) KING[s] |= at(s, d);
      for (var d : DIAGONAL) KING[s] |= at(s, d);
      PAWN[0][s] = at(s, new int[] {-1, 1}) | at(s, new int[] {1, 1});
      PAWN[1][s] = at(s, new int[] {-1, -1}) | at(s, new int[] {1, -1});
      ROOK_MASK[s] = inner(s, STRAIGHT);
      BISHOP_MASK[s] = inner(s, DIAGONAL);
      ROOK[s] = magic(s, STRAIGHT, ROOK_MASK, ROOK_MAGIC, ROOK_SHIFT);
      BISHOP[s] = magic(s, DIAGONAL, BISHOP_MASK, BISHOP_MAGIC, BISHOP_SHIFT);
    }
    for (int a = 0; a < 64; a++) for (int b = 0; b < 64; b++) {
      if (a == b) continue;
      long ab = 1L << a | 1L << b;
      if ((rook(a, 0) & 1L << b) != 0) { BETWEEN[a][b] = rook(a, ab) & rook(b, ab); LINE[a][b] = rook(a, 0) & rook(b, 0) | ab; }
      if ((bishop(a, 0) & 1L << b) != 0) { BETWEEN[a][b] = bishop(a, ab) & bishop(b, ab); LINE[a][b] = bishop(a, 0) & bishop(b, 0) | ab; }
    }
  }

  private static long at(int s, int[] d) { int f = (s & 7) + d[0], r = (s >> 3) + d[1]; return f < 0 || f > 7 || r < 0 || r > 7 ? 0 : 1L << r * 8 + f; }
  private static long slide(int s, int[][] directions, long occupied) {
    long out = 0;
    for (var d : directions) for (int i = 1; i < 8; i++) {
      long b = at(s, new int[] {d[0] * i, d[1] * i});
      out |= b;
      if (b == 0 || (b & occupied) != 0) break;
    }
    return out;
  }
  /** Sans les bords : une pièce au bord ne change rien à ce qui est atteint. */
  private static long inner(int s, int[][] directions) {
    long out = 0;
    for (var d : directions) for (int i = 1; i < 8; i++) { if (at(s, new int[] {d[0] * (i + 1), d[1] * (i + 1)}) == 0) break; out |= at(s, new int[] {d[0] * i, d[1] * i}); }
    return out;
  }
  /** Cherche un multiplicateur qui range chaque disposition des obstacles dans une case de tableau différente. */
  private static long[] magic(int s, int[][] directions, long[] masks, long[] magics, int[] shifts) {
    long mask = masks[s];
    int bits = Long.bitCount(mask), n = 1 << bits;
    long[] occupied = new long[n], reached = new long[n];
    long o = 0;
    for (int i = 0; i < n; i++) { occupied[i] = o; reached[i] = slide(s, directions, o); o = o - mask & mask; }
    shifts[s] = 64 - bits;
    search:
    for (;;) {
      long m = random() & random() & random();
      if (Long.bitCount(mask * m >>> 56) < 6) continue;
      var table = new long[n];
      for (int i = 0; i < n; i++) {
        int k = (int) (occupied[i] * m >>> shifts[s]);
        if (table[k] != 0 && table[k] != reached[i]) continue search;
        table[k] = reached[i];
      }
      magics[s] = m;
      return table;
    }
  }
  static long random() { seed ^= seed << 13; seed ^= seed >>> 7; seed ^= seed << 17; return seed; }

  static long rook(int s, long occupied) { return ROOK[s][(int) ((occupied & ROOK_MASK[s]) * ROOK_MAGIC[s] >>> ROOK_SHIFT[s])]; }
  static long bishop(int s, long occupied) { return BISHOP[s][(int) ((occupied & BISHOP_MASK[s]) * BISHOP_MAGIC[s] >>> BISHOP_SHIFT[s])]; }
  private Attacks() {}
}
