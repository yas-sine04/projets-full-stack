package fr.roque.chess;

import java.util.Arrays;

/**
 * Une position et le chemin qui y mène. Un coup est un entier : départ, arrivée (6 bits chacun), pièce de promotion (3 bits).
 * Pièces : 0 à 5 pour pion, cavalier, fou, tour, dame, roi ; plus 6 pour les noirs ; -1 pour une case vide.
 */
public final class Board {
  public static final int WHITE = 0, BLACK = 1, PAWN = 0, KNIGHT = 1, BISHOP = 2, ROOK = 3, QUEEN = 4, KING = 5;
  public static final String START = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1";
  static final String LETTERS = "PNBRQKpnbrqk";
  private static final long RANK_1 = 0xffL, RANK_3 = 0xff0000L, RANK_6 = 0xff0000000000L, RANK_8 = 0xffL << 56, FILE_A = 0x0101010101010101L, FILE_H = FILE_A << 7;
  private static final long[][] KEYS = new long[12][64];
  private static final long[] CASTLE_KEYS = new long[16], EP_KEYS = new long[8];
  private static final long BLACK_KEY;
  /** Ce qui reste du droit au roque quand cette case bouge. */
  private static final int[] KEEP = new int[64];
  static {
    for (var k : KEYS) for (int i = 0; i < 64; i++) k[i] = Attacks.random();
    for (int i = 1; i < 16; i++) CASTLE_KEYS[i] = Attacks.random();
    for (int i = 0; i < 8; i++) EP_KEYS[i] = Attacks.random();
    BLACK_KEY = Attacks.random();
    Arrays.fill(KEEP, 15);
    KEEP[4] = 12; KEEP[7] = 14; KEEP[0] = 13; KEEP[60] = 3; KEEP[63] = 11; KEEP[56] = 7;
  }

  public final long[] pieces = new long[12], sides = new long[2];
  public final byte[] squares = new byte[64];
  public int turn, fifty, number;
  private int castling, ep;
  public long hash;
  // Ce qu'il faut pour revenir en arrière.
  private long[] hashes = new long[512], states = new long[512];
  private int ply;

  public Board() { this(START); }
  public Board(String fen) {
    var p = fen.strip().split("\\s+");
    if (p.length < 1) throw new IllegalArgumentException("Position vide");
    Arrays.fill(squares, (byte) -1);
    int r = 7, f = 0;
    for (char c : p[0].toCharArray()) {
      if (c == '/') { if (f != 8 || --r < 0) throw bad(); f = 0; }
      else if (c >= '1' && c <= '8') f += c - '0';
      else { int k = LETTERS.indexOf(c); if (k < 0 || f > 7) throw bad(); put(k, r * 8 + f++); }
      if (f > 8) throw bad();
    }
    if (r != 0 || f != 8) throw bad();
    turn = p.length > 1 && p[1].equals("b") ? BLACK : WHITE;
    if (p.length > 1 && !p[1].matches("[wb]")) throw bad();
    if (p.length > 2) for (char c : p[2].toCharArray()) {
      int i = "KQkq".indexOf(c);
      if (i < 0) { if (c == '-') continue; throw bad(); }
      int side = i / 2, home = side == 0 ? 4 : 60;
      // Un droit au roque que la position contredit est oublié.
      if (squares[home] == KING + 6 * side && squares[i % 2 == 0 ? home + 3 : home - 4] == ROOK + 6 * side) castling |= 1 << i;
    }
    try {
      fifty = p.length > 4 ? Math.clamp(Integer.parseInt(p[4]), 0, 150) : 0;
      number = p.length > 5 ? Math.clamp(Integer.parseInt(p[5]), 1, 5000) : 1;
    } catch (NumberFormatException e) { throw bad(); }
    if (Long.bitCount(pieces[KING]) != 1 || Long.bitCount(pieces[KING + 6]) != 1 || ((pieces[PAWN] | pieces[PAWN + 6]) & (RANK_1 | RANK_8)) != 0 || Long.bitCount(sides[0]) > 16 || Long.bitCount(sides[1]) > 16) throw bad();
    if (attacked(king(1 - turn), turn, all())) throw new IllegalArgumentException("Le roi qui n'a pas le trait est en échec");
    ep = -1;
    if (p.length > 3 && p[3].matches("[a-h][36]")) ep(square(p[3]));
    if (turn == BLACK) hash ^= BLACK_KEY;
    hash ^= CASTLE_KEYS[castling];
  }
  private static IllegalArgumentException bad() { return new IllegalArgumentException("Position illisible ou impossible"); }

  public Board copy() {
    var b = new Board(fen());
    b.hashes = hashes.clone(); b.states = states.clone(); b.ply = ply;
    return b;
  }

  private void put(int piece, int s) { long b = 1L << s; pieces[piece] |= b; sides[piece / 6] |= b; squares[s] = (byte) piece; hash ^= KEYS[piece][s]; }
  private void take(int piece, int s) { long b = 1L << s; pieces[piece] ^= b; sides[piece / 6] ^= b; squares[s] = -1; hash ^= KEYS[piece][s]; }
  public long all() { return sides[0] | sides[1]; }
  public int king(int side) { return Long.numberOfTrailingZeros(pieces[KING + 6 * side]); }
  public static int square(String s) { return s.charAt(0) - 'a' + 8 * (s.charAt(1) - '1'); }
  public static String name(int s) { return "" + (char) ('a' + (s & 7)) + (char) ('1' + (s >> 3)); }
  public static int from(int move) { return move & 63; }
  public static int to(int move) { return move >> 6 & 63; }
  public static int promotion(int move) { return move >> 12; }
  public static String uci(int move) { return name(from(move)) + name(to(move)) + (promotion(move) == 0 ? "" : "nbrq".charAt(promotion(move) - 1)); }

  /** Les pièces, des deux camps, qui visent cette case. */
  public long attackers(int s, long occupied) {
    return Attacks.PAWN[1][s] & pieces[PAWN] | Attacks.PAWN[0][s] & pieces[PAWN + 6] | Attacks.KNIGHT[s] & (pieces[KNIGHT] | pieces[KNIGHT + 6]) | Attacks.KING[s] & (pieces[KING] | pieces[KING + 6])
        | Attacks.bishop(s, occupied) & diagonals() | Attacks.rook(s, occupied) & straights();
  }
  public long diagonals() { return pieces[BISHOP] | pieces[BISHOP + 6] | pieces[QUEEN] | pieces[QUEEN + 6]; }
  public long straights() { return pieces[ROOK] | pieces[ROOK + 6] | pieces[QUEEN] | pieces[QUEEN + 6]; }
  public static long reach(int type, int s, long occupied) {
    return switch (type) { case KNIGHT -> Attacks.KNIGHT[s]; case BISHOP -> Attacks.bishop(s, occupied); case ROOK -> Attacks.rook(s, occupied); case QUEEN -> Attacks.bishop(s, occupied) | Attacks.rook(s, occupied); case KING -> Attacks.KING[s]; default -> throw new IllegalArgumentException(); };
  }
  public static long pawnReach(int side, int s) { return Attacks.PAWN[side][s]; }
  private boolean attacked(int s, int by, long occupied) {
    int o = 6 * by;
    return (Attacks.KNIGHT[s] & pieces[KNIGHT + o] | Attacks.PAWN[1 - by][s] & pieces[PAWN + o] | Attacks.KING[s] & pieces[KING + o]) != 0
        || (Attacks.bishop(s, occupied) & (pieces[BISHOP + o] | pieces[QUEEN + o])) != 0 || (Attacks.rook(s, occupied) & (pieces[ROOK + o] | pieces[QUEEN + o])) != 0;
  }
  public boolean check() { return attacked(king(turn), 1 - turn, all()); }

  // Les coups

  public int[] legal() { var out = new int[256]; return Arrays.copyOf(out, legal(out, false)); }
  /** Écrit les coups légaux, et rend leur nombre. captures : seulement les prises et les promotions en dame. */
  public int legal(int[] out, boolean captures) {
    int n = 0, us = turn, them = 1 - us, o = 6 * us, k = king(us);
    long occupied = all(), own = sides[us], enemy = sides[them], checkers = attackers(k, occupied) & enemy, goal = captures ? enemy : ~own;
    for (long t = Attacks.KING[k] & goal; t != 0; t &= t - 1) { int s = Long.numberOfTrailingZeros(t); if (!attacked(s, them, occupied ^ 1L << k)) out[n++] = k | s << 6; }
    if ((checkers & checkers - 1) != 0) return n;
    // En échec : il faut prendre l'attaquant ou s'interposer.
    long block = checkers == 0 ? ~0L : checkers | Attacks.BETWEEN[k][Long.numberOfTrailingZeros(checkers)], pinned = 0;
    for (long p = Attacks.rook(k, 0) & straights() & enemy | Attacks.bishop(k, 0) & diagonals() & enemy; p != 0; p &= p - 1) {
      long b = Attacks.BETWEEN[k][Long.numberOfTrailingZeros(p)] & occupied;
      if (b != 0 && (b & b - 1) == 0) pinned |= b & own;
    }
    for (int type = KNIGHT; type <= QUEEN; type++) for (long p = pieces[type + o]; p != 0; p &= p - 1) {
      int s = Long.numberOfTrailingZeros(p);
      long t = reach(type, s, occupied) & goal & block;
      if ((pinned & 1L << s) != 0) t &= Attacks.LINE[k][s];
      for (; t != 0; t &= t - 1) out[n++] = s | Long.numberOfTrailingZeros(t) << 6;
    }
    if (!captures && checkers == 0 && (castling >> 2 * us & 3) != 0) {
      int home = us == WHITE ? 4 : 60;
      if ((castling >> 2 * us & 1) != 0 && (occupied & 3L << home + 1) == 0 && !attacked(home + 1, them, occupied) && !attacked(home + 2, them, occupied)) out[n++] = home | home + 2 << 6;
      if ((castling >> 2 * us & 2) != 0 && (occupied & 7L << home - 3) == 0 && !attacked(home - 1, them, occupied) && !attacked(home - 2, them, occupied)) out[n++] = home | home - 2 << 6;
    }
    int up = us == WHITE ? 8 : -8;
    long last = us == WHITE ? RANK_8 : RANK_1;
    for (long p = pieces[o]; p != 0; p &= p - 1) {
      int s = Long.numberOfTrailingZeros(p);
      long t = Attacks.PAWN[us][s] & enemy, one = 1L << s + up & ~occupied;
      if (captures) t |= one & last;
      else { t |= one; if (one != 0 && s >> 3 == (us == WHITE ? 1 : 6)) t |= 1L << s + 2 * up & ~occupied; }
      t &= block;
      if ((pinned & 1L << s) != 0) t &= Attacks.LINE[k][s];
      for (; t != 0; t &= t - 1) {
        int to = Long.numberOfTrailingZeros(t), m = s | to << 6;
        if ((1L << to & last) == 0) out[n++] = m;
        else { out[n++] = m | QUEEN << 12; if (!captures) { out[n++] = m | ROOK << 12; out[n++] = m | BISHOP << 12; out[n++] = m | KNIGHT << 12; } }
      }
      if (ep >= 0 && (Attacks.PAWN[us][s] & 1L << ep) != 0 && epLegal(s, us)) out[n++] = s | ep << 6;
    }
    return n;
  }
  /** Prendre en passant ôte deux pions d'une même rangée : le roi peut se retrouver à découvert. */
  private boolean epLegal(int s, int us) {
    int taken = ep + (us == WHITE ? -8 : 8), o = 6 * (1 - us), k = king(us);
    long after = all() ^ 1L << s ^ 1L << taken | 1L << ep, gone = ~(1L << taken);
    return (Attacks.bishop(k, after) & (pieces[BISHOP + o] | pieces[QUEEN + o])) == 0 && (Attacks.rook(k, after) & (pieces[ROOK + o] | pieces[QUEEN + o])) == 0
        && (Attacks.KNIGHT[k] & pieces[KNIGHT + o]) == 0 && (Attacks.PAWN[us][k] & pieces[PAWN + o] & gone) == 0;
  }
  /** La case n'est retenue que si la prise est vraiment possible : sinon deux positions identiques passeraient pour différentes. */
  private void ep(int s) {
    ep = s;
    int push = s + (turn == WHITE ? -8 : 8);
    boolean possible = squares[s] < 0 && s >> 3 == (turn == WHITE ? 5 : 2) && squares[push] == PAWN + 6 * (1 - turn) && squares[s + s - push] < 0;
    if (possible) { possible = false; for (long p = Attacks.PAWN[1 - turn][s] & pieces[PAWN + 6 * turn]; p != 0; p &= p - 1) possible |= epLegal(Long.numberOfTrailingZeros(p), turn); }
    if (possible) hash ^= EP_KEYS[s & 7]; else ep = -1;
  }

  /** Joue un coup, qui doit être légal. */
  public void make(int move) {
    int from = from(move), to = to(move), piece = squares[from], captured = squares[to], us = turn;
    remember(captured);
    if (ep >= 0) hash ^= EP_KEYS[ep & 7];
    fifty++;
    take(piece, from);
    if (captured >= 0) { take(captured, to); fifty = 0; }
    int next = -1;
    if (piece % 6 == PAWN) {
      fifty = 0;
      if (to == ep) take(PAWN + 6 * (1 - us), to + (us == WHITE ? -8 : 8));
      else if (Math.abs(to - from) == 16) next = (from + to) / 2;
    } else if (piece % 6 == KING && Math.abs(to - from) == 2) {
      int rook = ROOK + 6 * us;
      take(rook, to > from ? to + 1 : to - 2);
      put(rook, (from + to) / 2);
    }
    put(promotion(move) == 0 ? piece : promotion(move) + 6 * us, to);
    hash ^= CASTLE_KEYS[castling];
    castling &= KEEP[from] & KEEP[to];
    hash ^= CASTLE_KEYS[castling] ^ BLACK_KEY;
    turn = 1 - us;
    if (us == BLACK) number++;
    ep = -1;
    if (next >= 0) ep(next);
  }
  public void unmake(int move) {
    long s = states[--ply];
    int from = from(move), to = to(move), piece = squares[to], us = 1 - turn, captured = (int) (s & 15) - 1;
    take(piece, to);
    put(promotion(move) == 0 ? piece : PAWN + 6 * us, from);
    if (captured >= 0) put(captured, to);
    ep = (int) (s >> 8 & 127) - 1;
    if (piece % 6 == PAWN && to == ep && captured < 0) put(PAWN + 6 * (1 - us), to + (us == WHITE ? -8 : 8));
    else if (piece % 6 == KING && Math.abs(to - from) == 2) {
      int rook = ROOK + 6 * us;
      take(rook, (from + to) / 2);
      put(rook, to > from ? to + 1 : to - 2);
    }
    castling = (int) (s >> 4 & 15);
    fifty = (int) (s >> 16 & 255);
    turn = us;
    if (us == BLACK) number--;
    hash = hashes[ply];
  }
  /** Passe son tour : ce n'est pas un coup, mais le moteur s'en sert pour mesurer une menace. */
  public void pass() { remember(-1); if (ep >= 0) hash ^= EP_KEYS[ep & 7]; ep = -1; hash ^= BLACK_KEY; turn = 1 - turn; fifty = 0; }
  public void unpass() { long s = states[--ply]; ep = (int) (s >> 8 & 127) - 1; fifty = (int) (s >> 16 & 255); turn = 1 - turn; hash = hashes[ply]; }
  private void remember(int captured) {
    if (ply == hashes.length) { hashes = Arrays.copyOf(hashes, ply * 2); states = Arrays.copyOf(states, ply * 2); }
    hashes[ply] = hash;
    states[ply++] = captured + 1 | castling << 4 | (long) (ep + 1) << 8 | (long) fifty << 16;
  }

  // L'état de la partie

  /** Combien de fois cette position est apparue, celle-ci comprise. */
  public int repetitions() {
    int n = 1;
    for (int i = ply - 4, end = Math.max(0, ply - fifty); i >= end; i -= 2) if (hashes[i] == hash) n++;
    return n;
  }
  public boolean repeated() { for (int i = ply - 4, end = Math.max(0, ply - fifty); i >= end; i -= 2) if (hashes[i] == hash) return true; return false; }
  /** Ce camp n'a plus de quoi mater, même avec l'aide de l'autre. Même règle que python-chess. */
  public boolean cannotWin(int side) {
    int o = 6 * side, e = 6 - o;
    if ((pieces[PAWN + o] | pieces[ROOK + o] | pieces[QUEEN + o]) != 0) return false;
    if (pieces[KNIGHT + o] != 0) return Long.bitCount(sides[side]) <= 2 && (sides[1 - side] & ~pieces[KING + e] & ~pieces[QUEEN + e]) == 0;
    if (pieces[BISHOP + o] != 0) {
      long bishops = pieces[BISHOP] | pieces[BISHOP + 6], dark = 0xAA55AA55AA55AA55L;
      return ((bishops & dark) == 0 || (bishops & ~dark) == 0) && (pieces[PAWN] | pieces[PAWN + 6] | pieces[KNIGHT] | pieces[KNIGHT + 6]) == 0;
    }
    return true;
  }
  public enum End { MATE, STALEMATE, MATERIAL, SEVENTY_FIVE, FIVEFOLD }
  /** La partie est finie d'elle-même : pourquoi, ou null. */
  public End end() {
    boolean stuck = legal(new int[256], false) == 0;
    if (stuck) return check() ? End.MATE : End.STALEMATE;
    if (cannotWin(WHITE) && cannotWin(BLACK)) return End.MATERIAL;
    if (fifty >= 150) return End.SEVENTY_FIVE;
    return repetitions() >= 5 ? End.FIVEFOLD : null;
  }

  // Écrire, lire

  public String fen() {
    var out = new StringBuilder();
    for (int r = 7; r >= 0; r--) {
      int gap = 0;
      for (int f = 0; f < 8; f++) {
        int p = squares[r * 8 + f];
        if (p < 0) { gap++; continue; }
        if (gap > 0) { out.append(gap); gap = 0; }
        out.append(LETTERS.charAt(p));
      }
      if (gap > 0) out.append(gap);
      if (r > 0) out.append('/');
    }
    out.append(turn == WHITE ? " w " : " b ");
    if (castling == 0) out.append('-'); else for (int i = 0; i < 4; i++) if ((castling >> i & 1) != 0) out.append("KQkq".charAt(i));
    return out.append(' ').append(ep < 0 ? "-" : name(ep)).append(' ').append(fifty).append(' ').append(number).toString();
  }
  /** Le coup légal écrit ainsi (« e2e4 », « e7e8q »), ou 0. */
  public int move(String uci) {
    for (int m : legal()) if (uci(m).equals(uci)) return m;
    return 0;
  }
  public long perft(int depth) {
    var moves = new int[256];
    int n = legal(moves, false);
    if (depth <= 1) return depth == 0 ? 1 : n;
    long total = 0;
    for (int i = 0; i < n; i++) { make(moves[i]); total += perft(depth - 1); unmake(moves[i]); }
    return total;
  }
}
