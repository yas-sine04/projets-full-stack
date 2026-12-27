package fr.roque.engine;

import fr.roque.chess.Board;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.util.List;
import java.util.Random;
import java.util.stream.Collectors;

/** Le moteur seul, pour les logiciels d'échecs et les tournois entre moteurs : java -cp roque.jar fr.roque.engine.Uci */
public final class Uci {
  private Uci() {}

  public static void main(String[] args) throws IOException {
    var out = new PrintStream(System.out, true);
    var in = new BufferedReader(new InputStreamReader(System.in));
    var search = new Search(21);
    var random = new Random();
    var board = new Board();
    int level = Search.LEVELS;
    Thread thinking = null;
    for (String l; (l = in.readLine()) != null;) {
      var w = List.of(l.strip().split("\\s+"));
      switch (w.getFirst()) {
        case "uci" -> out.println("id name Roque\nid author Roque\noption name Level type spin default 8 min 1 max 8\nuciok");
        case "isready" -> out.println("readyok");
        case "setoption" -> { if (l.toLowerCase().contains("name level value ")) level = Math.clamp(Integer.parseInt(w.getLast()), 1, Search.LEVELS); }
        case "ucinewgame" -> { finish(thinking, search); search.forget(); }
        case "position" -> {
          finish(thinking, search);
          int m = w.indexOf("moves");
          board = new Board(w.get(1).equals("fen") ? String.join(" ", w.subList(2, m < 0 ? w.size() : m)) : Board.START);
          if (m > 0) for (var u : w.subList(m + 1, w.size())) board.make(board.move(u));
        }
        case "go" -> {
          finish(thinking, search);
          var b = board;
          var side = board.turn == Board.WHITE ? "w" : "b";
          long left = number(w, side + "time", 0), move = number(w, "movetime", left > 0 ? Math.clamp(left / number(w, "movestogo", 28) + number(w, side + "inc", 0) * 3 / 4, 1, Math.max(1, left - 60)) : 0), nodes = number(w, "nodes", Long.MAX_VALUE);
          int depth = (int) number(w, "depth", 80), strength = level;
          thinking = Thread.ofPlatform().start(() -> {
            long t = System.nanoTime();
            int best = strength < Search.LEVELS ? search.choose(b, strength, random) : search.best(b, depth, nodes, move, r -> {
              long ms = (System.nanoTime() - t) / 1_000_000;
              out.println("info depth " + r.depth() + " score " + (r.mate() != 0 ? "mate " + r.mate() : "cp " + r.score()) + " nodes " + r.nodes() + " nps " + r.nodes() * 1000 / Math.max(1, ms) + " time " + ms + " pv " + r.moves().stream().map(Board::uci).collect(Collectors.joining(" ")));
            }).best();
            out.println("bestmove " + (best == 0 ? "0000" : Board.uci(best)));
          });
        }
        case "stop" -> finish(thinking, search);
        case "quit" -> { finish(thinking, search); return; }
        default -> { }
      }
    }
    if (thinking != null) try { thinking.join(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
  }
  private static void finish(Thread t, Search s) { if (t == null) return; while (t.isAlive()) { s.stop = true; try { t.join(5); } catch (InterruptedException e) { return; } } }
  private static long number(List<String> w, String name, long otherwise) { int i = w.indexOf(name); return i < 0 || i + 1 >= w.size() ? otherwise : Long.parseLong(w.get(i + 1)); }
}
