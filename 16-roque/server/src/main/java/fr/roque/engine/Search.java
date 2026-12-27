package fr.roque.engine;

import static fr.roque.chess.Board.*;

import fr.roque.chess.Board;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import java.util.random.RandomGenerator;

/** Cherche le meilleur coup : alpha-bêta par approfondissements successifs. Un objet par fil d'exécution. */
public final class Search {
  public static final int MATE = 30_000, NEAR_MATE = MATE - 500;
  private static final int MAX = 100, INFINITE = 32_000, EXACT = 1, LOWER = 2, UPPER = 3;
  /** score : centièmes de pion pour le camp au trait, ou ±(MATE - demi-coups) ; moves : la suite attendue. */
  public record Result(int score, int depth, long nodes, List<Integer> moves) {
    public int best() { return moves.isEmpty() ? 0 : moves.getFirst(); }
    /** Coups avant le mat, négatif si on le subit ; 0 si pas de mat en vue. */
    public int mate() { return score > NEAR_MATE ? (MATE - score + 1) / 2 : score < -NEAR_MATE ? -(MATE + score) / 2 : 0; }
  }
  private static final class Stop extends RuntimeException { private static final long serialVersionUID = 1; Stop() { super(null, null, false, false); } }
  private static final Stop STOP = new Stop();
  private static final int[][] LATER = new int[64][64];
  static { for (int d = 1; d < 64; d++) for (int n = 1; n < 64; n++) LATER[d][n] = (int) (0.6 + Math.log(d) * Math.log(n) / 2.2); }

  private final long[] keys, data;
  private final int[][] killers = new int[MAX + 4][2], history = new int[12][64], line = new int[MAX + 2][MAX + 2], moves = new int[MAX + 4][256], scores = new int[MAX + 4][256];
  private final int[] length = new int[MAX + 2], evals = new int[MAX + 4];
  private Board board;
  private long nodes, maxNodes, deadline;
  private boolean started;
  public volatile boolean stop;

  /** bits : la mémoire retient 2^bits positions, de 16 octets. */
  public Search(int bits) { keys = new long[1 << bits]; data = new long[1 << bits]; }
  public void forget() { Arrays.fill(keys, 0); Arrays.fill(data, 0); for (var h : history) Arrays.fill(h, 0); }

  public Result best(Board b, int maxDepth, long maxNodes, long millis, Consumer<Result> each) {
    prepare(b, maxNodes, millis);
    var found = new Result(0, 0, 0, List.of());
    int score = 0;
    try {
      for (int depth = 1; depth <= Math.min(maxDepth, MAX - 20); depth++) {
        int window = depth < 5 ? INFINITE : 25;
        for (;;) {
          int low = Math.max(-INFINITE, score - window), high = Math.min(INFINITE, score + window);
          int s = search(depth, low, high, 0, true);
          if (s > low && s < high) { score = s; break; }
          score = s; window = window > 400 ? INFINITE : window * 4;
        }
        var pv = new ArrayList<Integer>();
        for (int i = 0; i < length[0]; i++) pv.add(line[0][i]);
        found = new Result(score, depth, nodes, pv);
        started = true;
        if (each != null) each.accept(found);
        // Un mat trouvé et vérifié ne sera pas amélioré.
        if (Math.abs(score) > NEAR_MATE && depth > 2 * (MATE - Math.abs(score))) break;
        if (millis > 0 && System.nanoTime() > deadline - millis * 550_000) break;
      }
    } catch (Stop e) { rewind(); }
    if (found.moves.isEmpty()) { var l = board.legal(); if (l.length > 0) found = new Result(score, 0, nodes, List.of(l[0])); }
    return found;
  }

  private int depthNow;
  private final int[] path = new int[MAX + 4];
  private void play(int m) { path[depthNow++] = m; if (m == 0) board.pass(); else board.make(m); }
  private void back() { int m = path[--depthNow]; if (m == 0) board.unpass(); else board.unmake(m); }
  private void rewind() { while (depthNow > 0) back(); }
  private void prepare(Board b, long maxNodes, long millis) {
    board = b.copy();
    nodes = 0; depthNow = 0; started = false; stop = false;
    this.maxNodes = maxNodes;
    deadline = millis > 0 ? System.nanoTime() + millis * 1_000_000 : Long.MAX_VALUE;
    for (var k : killers) Arrays.fill(k, 0);
    for (var h : history) for (int i = 0; i < 64; i++) h[i] /= 4;
  }

  private int search(int depth, int alpha, int beta, int ply, boolean mayPass) {
    length[ply] = 0;
    if ((++nodes & 1023) == 0 && started && (stop || nodes > maxNodes || System.nanoTime() > deadline)) throw STOP;
    boolean check = board.check(), wide = beta - alpha > 1;
    if (ply > 0) {
      if (board.repeated() || board.fifty >= 100 || (board.pieces[0] | board.pieces[6]) == 0 && board.cannotWin(WHITE) && board.cannotWin(BLACK)) return board.fifty >= 100 && check && board.legal().length == 0 ? -MATE + ply : 0;
      alpha = Math.max(alpha, -MATE + ply); beta = Math.min(beta, MATE - ply - 1);
      if (alpha >= beta) return alpha;
    }
    if (check && ply < MAX - 10) depth++;
    if (depth <= 0 || ply >= MAX - 1) return quiet(alpha, beta, ply);

    int slot = (int) board.hash & keys.length - 1, hint = 0;
    if (keys[slot] == board.hash) {
      long d = data[slot];
      hint = (int) (d & 0x7fff);
      if (!wide && ply > 0 && (d >> 32 & 255) >= depth) {
        int s = (short) (d >> 16), bound = (int) (d >> 40 & 3);
        if (s > NEAR_MATE) s -= ply; else if (s < -NEAR_MATE) s += ply;
        if (bound == EXACT || bound == LOWER && s >= beta || bound == UPPER && s <= alpha) return s;
      }
    }
    int eval = evals[ply] = check ? -INFINITE : Eval.of(board);
    boolean better = !check && ply >= 2 && eval > evals[ply - 2];
    if (!wide && !check && Math.abs(beta) < NEAR_MATE) {
      if (depth <= 7 && eval - 85 * (depth - (better ? 1 : 0)) >= beta) return eval;
      // Si passer son tour suffit déjà, un vrai coup suffira. Faux dans certaines finales de pions.
      if (mayPass && depth >= 3 && eval >= beta && Eval.material(board, board.turn) > 0) {
        play(0);
        int s = -search(depth - 3 - depth / 4, -beta, -beta + 1, ply + 1, false);
        back();
        if (s >= beta) return s > NEAR_MATE ? beta : s;
      }
      if (depth <= 3 && eval + 180 * depth < alpha) { int s = quiet(alpha, beta, ply); if (s <= alpha) return s; }
    }
    if (hint == 0 && depth >= 5) depth--;

    int[] list = moves[ply], rank = scores[ply];
    int n = board.legal(list, false), best = -INFINITE, chosen = 0, first = alpha;
    if (n == 0) return check ? -MATE + ply : 0;
    for (int i = 0; i < n; i++) rank[i] = rank(list[i], hint, ply);
    int quiets = 0;
    for (int i = 0; i < n; i++) {
      int m = next(list, rank, i, n), piece = board.squares[from(m)], to = to(m);
      boolean calm = board.squares[to] < 0 && promotion(m) == 0;
      if (calm) quiets++;
      boolean vain = best > -NEAR_MATE && !wide && !check && (calm && depth <= 5 && (quiets > 4 + depth * depth * (better ? 2 : 1) || eval + 110 + 100 * depth <= alpha) || depth <= 6 && (calm || rank[i] < 0) && exchange(m) < (calm ? -50 : -90) * depth);
      play(m);
      // Un coup d'apparence inutile qui donne échec mérite toujours un regard : c'est ainsi que commencent les mats.
      boolean checks = board.check();
      if (vain && !checks) { back(); continue; }
      int s, d = depth - 1;
      if (i == 0) s = -search(d, -beta, -alpha, ply + 1, true);
      else {
        int less = 0;
        if (depth >= 3 && i >= 3 && calm && !check && !checks) {
          less = LATER[Math.min(63, depth)][Math.min(63, i)] - (wide ? 1 : 0) - (m == killers[ply][0] || m == killers[ply][1] ? 1 : 0) + (better ? 0 : 1) - Math.clamp(history[piece][to] / 5000, -1, 2);
          less = Math.clamp(less, 0, d - 1);
        }
        s = -search(d - less, -alpha - 1, -alpha, ply + 1, true);
        if (s > alpha && less > 0) s = -search(d, -alpha - 1, -alpha, ply + 1, true);
        if (s > alpha && s < beta) s = -search(d, -beta, -alpha, ply + 1, true);
      }
      back();
      if (s > best) {
        best = s;
        if (s > alpha) {
          alpha = s; chosen = m;
          line[ply][0] = m;
          System.arraycopy(line[ply + 1], 0, line[ply], 1, length[ply + 1]);
          length[ply] = length[ply + 1] + 1;
        }
      }
      if (alpha >= beta) {
        if (calm) {
          if (killers[ply][0] != m) { killers[ply][1] = killers[ply][0]; killers[ply][0] = m; }
          int gain = Math.min(1600, depth * depth * 16);
          reward(piece, to, gain);
          for (int j = 0; j < i; j++) if (board.squares[to(list[j])] < 0) reward(board.squares[from(list[j])], to(list[j]), -gain);
        }
        break;
      }
    }
    int kept = best > NEAR_MATE ? best + ply : best < -NEAR_MATE ? best - ply : best, bound = best >= beta ? LOWER : best > first ? EXACT : UPPER;
    keys[slot] = board.hash;
    data[slot] = (chosen != 0 ? chosen : hint) | (long) (kept & 0xffff) << 16 | (long) Math.min(255, depth) << 32 | (long) bound << 40;
    return best;
  }
  private void reward(int piece, int to, int gain) { history[piece][to] += gain - history[piece][to] * Math.abs(gain) / 16_000; }

  /** Au bout : seulement les prises, jusqu'à une position calme. */
  private int quiet(int alpha, int beta, int ply) {
    length[ply] = 0;
    if ((++nodes & 1023) == 0 && started && (stop || nodes > maxNodes || System.nanoTime() > deadline)) throw STOP;
    boolean check = board.check();
    int best = check ? -MATE + ply : Eval.of(board);
    if (ply >= MAX - 1) return check ? 0 : best;
    if (best >= beta) return best;
    int stand = best;
    alpha = Math.max(alpha, best);
    int[] list = moves[ply], rank = scores[ply];
    int n = board.legal(list, !check);
    for (int i = 0; i < n; i++) rank[i] = rank(list[i], 0, ply);
    for (int i = 0; i < n; i++) {
      int m = next(list, rank, i, n);
      if (!check && (rank[i] < 0 || stand + 200 + (board.squares[to(m)] < 0 ? 900 : Eval.VALUE[board.squares[to(m)] % 6]) < alpha)) continue;
      play(m);
      int s = -quiet(-beta, -alpha, ply + 1);
      back();
      if (s > best) { best = s; alpha = Math.max(alpha, s); if (alpha >= beta) break; }
    }
    return best;
  }

  private int rank(int m, int hint, int ply) {
    if (m == hint) return 2_000_000;
    int taken = board.squares[to(m)];
    if (promotion(m) == QUEEN) return 1_500_000;
    if (taken >= 0) return (exchange(m) >= 0 ? 1_000_000 : -100_000) + Eval.VALUE[taken % 6] * 10 - board.squares[from(m)] % 6;
    if (m == killers[ply][0]) return 900_000;
    if (m == killers[ply][1]) return 800_000;
    return 20_000 + history[board.squares[from(m)]][to(m)] - (promotion(m) != 0 ? 40_000 : 0);
  }
  private static int next(int[] list, int[] rank, int i, int n) {
    int b = i;
    for (int j = i + 1; j < n; j++) if (rank[j] > rank[b]) b = j;
    int m = list[b], r = rank[b];
    list[b] = list[i]; rank[b] = rank[i]; list[i] = m; rank[i] = r;
    return m;
  }

  /** Ce que rapporte la suite de prises sur cette case, chacun reprenant avec sa pièce la moins chère. */
  int exchange(int m) {
    int to = to(m), from = from(m), side = board.turn, d = 0, piece = board.squares[from] % 6;
    int[] gain = new int[32];
    long occupied = board.all() ^ 1L << from;
    int taken = board.squares[to];
    if (taken < 0 && piece == PAWN && (from & 7) != (to & 7)) { taken = PAWN; occupied ^= 1L << to + (side == WHITE ? -8 : 8); }
    gain[0] = taken < 0 ? 0 : Eval.VALUE[taken % 6];
    if (promotion(m) != 0) { piece = promotion(m); gain[0] += Eval.VALUE[piece] - 100; }
    for (;;) {
      side = 1 - side;
      long all = board.attackers(to, occupied) & occupied & board.sides[side];
      if (all == 0) break;
      int type = 0;
      while ((all & board.pieces[type + 6 * side]) == 0) type++;
      if (type == KING && (board.attackers(to, occupied) & occupied & board.sides[1 - side]) != 0) break;
      d++;
      gain[d] = Eval.VALUE[piece] - gain[d - 1];
      occupied ^= Long.lowestOneBit(all & board.pieces[type + 6 * side]);
      piece = type;
      if (d == 31) break;
    }
    while (d > 0) { gain[d - 1] = -Math.max(-gain[d - 1], gain[d]); d--; }
    return gain[0];
  }

  // Jouer à la portée d'un être humain

  public static final int LEVELS = 8;
  private static final int[] DEPTH = {1, 1, 2, 2, 3, 4, 6}, BLUR = {260, 150, 110, 60, 40, 22, 9};
  /** Les niveaux faibles regardent moins loin et jugent moins juste. Le dernier donne tout ce qu'il a pendant une seconde. */
  public int choose(Board b, int level, RandomGenerator random) {
    if (level >= LEVELS) return best(b, MAX, Long.MAX_VALUE, 1000, null).best();
    prepare(b, 400_000, 1500);
    int blur = BLUR[level - 1], chosen = 0;
    var legal = board.legal();
    try {
      for (int depth = 1; depth <= DEPTH[level - 1]; depth++) {
        double top = -1e9; int pick = 0;
        for (int m : legal) {
          play(m);
          int floor = top < -INFINITE ? -INFINITE : (int) Math.max(-INFINITE, top - 4 * blur);
          double s = -search(depth - 1, -INFINITE, -floor, 1, true) + random.nextGaussian() * blur;
          back();
          if (s > top) { top = s; pick = m; }
        }
        chosen = pick; started = true;
      }
    } catch (Stop e) { rewind(); }
    return chosen;
  }
}
