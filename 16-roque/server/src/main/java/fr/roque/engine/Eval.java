package fr.roque.engine;

import static fr.roque.chess.Board.*;

import fr.roque.chess.Board;

/** Estime une position, en centièmes de pion, du point de vue du camp au trait. Valeurs des pièces par case : tables PeSTO de Ronald Friederich. */
final class Eval {
  static final int[] VALUE = {100, 320, 330, 500, 950, 20_000};
  private static final int[] MG = {82, 337, 365, 477, 1025, 0}, EG = {94, 281, 297, 512, 936, 0}, WEIGHT = {0, 1, 1, 2, 4, 0};
  // Lues comme un échiquier vu par les blancs : a8 en premier.
  private static final int[][] MG_AT = {
      {0, 0, 0, 0, 0, 0, 0, 0, 98, 134, 61, 95, 68, 126, 34, -11, -6, 7, 26, 31, 65, 56, 25, -20, -14, 13, 6, 21, 23, 12, 17, -23, -27, -2, -5, 12, 17, 6, 10, -25, -26, -4, -4, -10, 3, 3, 33, -12, -35, -1, -20, -23, -15, 24, 38, -22, 0, 0, 0, 0, 0, 0, 0, 0},
      {-167, -89, -34, -49, 61, -97, -15, -107, -73, -41, 72, 36, 23, 62, 7, -17, -47, 60, 37, 65, 84, 129, 73, 44, -9, 17, 19, 53, 37, 69, 18, 22, -13, 4, 16, 13, 28, 19, 21, -8, -23, -9, 12, 10, 19, 17, 25, -16, -29, -53, -12, -3, -1, 18, -14, -19, -105, -21, -58, -33, -17, -28, -19, -23},
      {-29, 4, -82, -37, -25, -42, 7, -8, -26, 16, -18, -13, 30, 59, 18, -47, -16, 37, 43, 40, 35, 50, 37, -2, -4, 5, 19, 50, 37, 37, 7, -2, -6, 13, 13, 26, 34, 12, 10, 4, 0, 15, 15, 15, 14, 27, 18, 10, 4, 15, 16, 0, 7, 21, 33, 1, -33, -3, -14, -21, -13, -12, -39, -21},
      {32, 42, 32, 51, 63, 9, 31, 43, 27, 32, 58, 62, 80, 67, 26, 44, -5, 19, 26, 36, 17, 45, 61, 16, -24, -11, 7, 26, 24, 35, -8, -20, -36, -26, -12, -1, 9, -7, 6, -23, -45, -25, -16, -17, 3, 0, -5, -33, -44, -16, -20, -9, -1, 11, -6, -71, -19, -13, 1, 17, 16, 7, -37, -26},
      {-28, 0, 29, 12, 59, 44, 43, 45, -24, -39, -5, 1, -16, 57, 28, 54, -13, -17, 7, 8, 29, 56, 47, 57, -27, -27, -16, -16, -1, 17, -2, 1, -9, -26, -9, -10, -2, -4, 3, -3, -14, 2, -11, -2, -5, 2, 14, 5, -35, -8, 11, 2, 8, 15, -3, 1, -1, -18, -9, 10, -15, -25, -31, -50},
      {-65, 23, 16, -15, -56, -34, 2, 13, 29, -1, -20, -7, -8, -4, -38, -29, -9, 24, 2, -16, -20, 6, 22, -22, -17, -20, -12, -27, -30, -25, -14, -36, -49, -1, -27, -39, -46, -44, -33, -51, -14, -14, -22, -46, -44, -30, -15, -27, 1, 7, -8, -64, -43, -16, 9, 8, -15, 36, 12, -54, 8, -28, 24, 14}};
  private static final int[][] EG_AT = {
      {0, 0, 0, 0, 0, 0, 0, 0, 178, 173, 158, 134, 147, 132, 165, 187, 94, 100, 85, 67, 56, 53, 82, 84, 32, 24, 13, 5, -2, 4, 17, 17, 13, 9, -3, -7, -7, -8, 3, -1, 4, 7, -6, 1, 0, -5, -1, -8, 13, 8, 8, 10, 13, 0, 2, -7, 0, 0, 0, 0, 0, 0, 0, 0},
      {-58, -38, -13, -28, -31, -27, -63, -99, -25, -8, -25, -2, -9, -25, -24, -52, -24, -20, 10, 9, -1, -9, -19, -41, -17, 3, 22, 22, 22, 11, 8, -18, -18, -6, 16, 25, 16, 17, 4, -18, -23, -3, -1, 15, 10, -3, -20, -22, -42, -20, -10, -5, -2, -20, -23, -44, -29, -51, -23, -15, -22, -18, -50, -64},
      {-14, -21, -11, -8, -7, -9, -17, -24, -8, -4, 7, -12, -3, -13, -4, -14, 2, -8, 0, -1, -2, 6, 0, 4, -3, 9, 12, 9, 14, 10, 3, 2, -6, 3, 13, 19, 7, 10, -3, -9, -12, -3, 8, 10, 13, 3, -7, -15, -14, -18, -7, -1, 4, -9, -15, -27, -23, -9, -23, -5, -9, -16, -5, -17},
      {13, 10, 18, 15, 12, 12, 8, 5, 11, 13, 13, 11, -3, 3, 8, 3, 7, 7, 7, 5, 4, -3, -5, -3, 4, 3, 13, 1, 2, 1, -1, 2, 3, 5, 8, 4, -5, -6, -8, -11, -4, 0, -5, -1, -7, -12, -8, -16, -6, -6, 0, 2, -9, -9, -11, -3, -9, 2, 3, -1, -5, -13, 4, -20},
      {-9, 22, 22, 27, 27, 19, 10, 20, -17, 20, 32, 41, 58, 25, 30, 0, -20, 6, 9, 49, 47, 35, 19, 9, 3, 22, 24, 45, 57, 40, 57, 36, -18, 28, 19, 47, 31, 34, 39, 23, -16, -27, 15, 6, 9, 17, 10, 5, -22, -23, -30, -16, -16, -23, -36, -32, -33, -28, -22, -43, -5, -32, -20, -41},
      {-74, -35, -18, -18, -11, 15, 4, -17, -12, 17, 14, 17, 17, 38, 23, 11, 10, 17, 23, 15, 20, 45, 44, 13, -8, 22, 24, 27, 26, 33, 26, 3, -18, -4, 21, 24, 27, 23, 9, -11, -19, -3, 11, 21, 23, 16, 7, -9, -27, -11, 4, 13, 14, 4, -5, -17, -53, -34, -21, -11, -28, -14, -24, -43}};
  private static final int[] PASSED_MG = {0, 0, 5, 10, 20, 40, 70, 0}, PASSED_EG = {0, 10, 15, 30, 55, 95, 150, 0}, MOVES = {0, 4, 4, 2, 1}, USUAL = {0, 4, 6, 7, 13}, THREAT = {0, 20, 20, 35, 60};
  private static final long[][] AHEAD = new long[2][64];
  private static final long[] FILES = new long[8], SIDES = new long[8];
  static {
    for (int f = 0; f < 8; f++) FILES[f] = 0x0101010101010101L << f;
    for (int f = 0; f < 8; f++) SIDES[f] = (f > 0 ? FILES[f - 1] : 0) | (f < 7 ? FILES[f + 1] : 0);
    for (int s = 0; s < 64; s++) {
      long wide = FILES[s & 7] | SIDES[s & 7];
      AHEAD[WHITE][s] = s >> 3 == 7 ? 0 : wide & ~0L << 8 * ((s >> 3) + 1);
      AHEAD[BLACK][s] = s >> 3 == 0 ? 0 : wide & (1L << 8 * (s >> 3)) - 1;
    }
  }
  private Eval() {}

  static int of(Board b) {
    int mg = 0, eg = 0, phase = 0;
    long all = b.all();
    for (int side = 0; side < 2; side++) {
      int sign = side == b.turn ? 1 : -1, o = 6 * side, m = 0, e = 0, flip = side == WHITE ? 56 : 0, danger = 0;
      long own = b.sides[side], pawns = b.pieces[o], theirs = b.pieces[6 - o];
      int target = b.king(1 - side);
      long zone = reach(KING, target, 0) | 1L << target, guarded = pawnsReach(theirs, 1 - side);
      for (long p = pawns; p != 0; p &= p - 1) {
        int s = Long.numberOfTrailingZeros(p), f = s & 7, r = side == WHITE ? s >> 3 : 7 - (s >> 3);
        m += MG[0] + MG_AT[0][s ^ flip]; e += EG[0] + EG_AT[0][s ^ flip];
        if ((AHEAD[side][s] & theirs) == 0 && (AHEAD[side][s] & FILES[f] & pawns) == 0) {
          m += PASSED_MG[r]; e += PASSED_EG[r];
          int front = side == WHITE ? s + 8 : s - 8;
          // En finale, le roi escorte ou arrête le pion.
          e += r * (distance(b.king(1 - side), front) * 4 - distance(b.king(side), front) * 2);
          if ((all & 1L << front) != 0) e -= PASSED_EG[r] / 3;
        }
        if ((SIDES[f] & pawns) == 0) { m -= 12; e -= 14; }
        if ((AHEAD[side][s] & FILES[f] & pawns) != 0) { m -= 8; e -= 20; }
      }
      for (int type = KNIGHT; type <= QUEEN; type++) for (long p = b.pieces[type + o]; p != 0; p &= p - 1) {
        int s = Long.numberOfTrailingZeros(p);
        m += MG[type] + MG_AT[type][s ^ flip]; e += EG[type] + EG_AT[type][s ^ flip];
        phase += WEIGHT[type];
        long reach = reach(type, s, all);
        int free = Long.bitCount(reach & ~own & ~guarded) - USUAL[type];
        m += free * MOVES[type]; e += free * MOVES[type];
        if ((reach & zone) != 0) danger += THREAT[type] * Long.bitCount(reach & zone);
        if (type == ROOK && (FILES[s & 7] & pawns) == 0) { boolean open = (FILES[s & 7] & theirs) == 0; m += open ? 28 : 12; e += open ? 12 : 6; }
      }
      if (Long.bitCount(b.pieces[BISHOP + o]) >= 2) { m += 25; e += 45; }
      if (b.pieces[QUEEN + o] != 0) m += danger * danger / 900;
      int k = b.king(side);
      m += MG_AT[KING][k ^ flip]; e += EG_AT[KING][k ^ flip];
      long shield = (FILES[k & 7] | SIDES[k & 7]) & pawns & (side == WHITE ? 0xffffffL << 8 * Math.min(5, (k >> 3) + 1) : 0xffffffL << 8 * Math.max(0, (k >> 3) - 3));
      m += 9 * Math.min(3, Long.bitCount(shield));
      mg += sign * m; eg += sign * e;
    }
    phase = Math.min(24, phase);
    int score = (mg * phase + eg * (24 - phase)) / 24;
    // Sans pion, une pièce mineure de plus ne gagne pas.
    int ahead = score > 0 ? b.turn : 1 - b.turn;
    if (b.pieces[6 * ahead] == 0 && material(b, ahead) - material(b, 1 - ahead) < 400) score /= 8;
    return score * (200 - b.fifty) / 200 + 12;
  }
  static int material(Board b, int side) { int n = 0; for (int t = KNIGHT; t <= QUEEN; t++) n += Long.bitCount(b.pieces[t + 6 * side]) * VALUE[t]; return n; }
  private static long pawnsReach(long pawns, int side) { long l = pawns & ~FILES[0], r = pawns & ~FILES[7]; return side == WHITE ? l << 7 | r << 9 : l >>> 9 | r >>> 7; }
  private static int distance(int a, int b) { return Math.max(Math.abs((a & 7) - (b & 7)), Math.abs((a >> 3) - (b >> 3))); }
}
