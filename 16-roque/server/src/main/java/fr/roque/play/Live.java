package fr.roque.play;

import fr.roque.Db;
import fr.roque.chess.Board;
import fr.roque.chess.San;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** Une partie en mémoire. Tout ce qui la lit ou la change tient son verrou. */
final class Live {
  record Move(int move, String uci, String san, String fen, Integer left) {}
  final String id, start, pace;
  final Long[] players;
  final String[] names;
  final Integer level, increment, ownRating[] = new Integer[2], gains[] = new Integer[2];
  final Double minutes;
  final boolean rated;
  final Long owner;
  final Instant created;
  Board board;
  final List<Move> moves = new ArrayList<>();
  final long[] left;
  Instant turnAt, ended;
  int offer = -1, again = -1;
  String status, reason, rematch, analysis, tags;
  boolean analysing;
  Openings.Opening opening;
  java.util.concurrent.ScheduledFuture<?> alarm;

  Live(ResultSet r) throws SQLException {
    id = r.getString("id"); start = r.getString("start"); pace = r.getString("pace");
    players = new Long[] {r.getObject("white", Long.class), r.getObject("black", Long.class)};
    names = new String[] {r.getString("white_name"), r.getString("black_name")};
    level = r.getObject("level", Integer.class); increment = r.getObject("increment", Integer.class);
    var m = r.getBigDecimal("minutes"); minutes = m == null ? null : m.doubleValue();
    rated = r.getBoolean("rated"); owner = r.getObject("owner", Long.class); created = Db.instant(r, "created"); ended = Db.instant(r, "ended");
    left = new long[] {r.getLong("white_ms"), r.getLong("black_ms")};
    turnAt = Db.instant(r, "turn_at");
    var o = r.getObject("draw_offer", Integer.class); offer = o == null ? -1 : o;
    status = r.getString("status"); reason = r.getString("reason"); rematch = r.getString("rematch"); analysis = r.getString("analysis"); tags = r.getString("tags"); analysing = r.getTimestamp("analysing") != null;
    ownRating[0] = r.getObject("white_rating", Integer.class); ownRating[1] = r.getObject("black_rating", Integer.class);
    gains[0] = r.getObject("white_gain", Integer.class); gains[1] = r.getObject("black_gain", Integer.class);
    board = new Board(start);
    var clocks = (Integer[]) r.getArray("clocks").getArray();
    if (start.equals(Board.START) || Openings.of(board) != null) opening = Openings.of(board);
    int i = 0;
    for (var u : r.getString("moves").isEmpty() ? new String[0] : r.getString("moves").split(" ")) { add(board.move(u), i < clocks.length ? clocks[i] : null); i++; }
  }

  void add(int move, Integer left) {
    var san = San.write(board, move);
    board.make(move);
    moves.add(new Move(move, Board.uci(move), san, board.fen(), left));
    var o = Openings.of(board);
    if (o != null) opening = o;
  }
  void back(int plies) {
    for (int i = 0; i < plies; i++) board.unmake(moves.removeLast().move);
    var kept = List.copyOf(moves);
    moves.clear(); board = new Board(start); opening = null;
    for (var m : kept) add(m.move, m.left);
  }

  boolean playing() { return status.equals("playing"); }
  boolean timed() { return minutes != null; }
  /** Les pendules partent quand chacun a joué une fois. */
  boolean running() { return playing() && timed() && moves.size() >= 2; }
  int side(long player) { return players[0] != null && players[0] == player ? 0 : players[1] != null && players[1] == player ? 1 : -1; }
  long left(int side, Instant now) { return running() && board.turn == side ? left[side] - Math.max(0, now.toEpochMilli() - turnAt.toEpochMilli()) : left[side]; }
  boolean claimable() { return board.repetitions() >= 3 || board.fifty >= 100; }
  String uci() { return moves.stream().map(Move::uci).collect(Collectors.joining(" ")); }
  Integer[] clocks() { return moves.stream().map(Move::left).filter(java.util.Objects::nonNull).toArray(Integer[]::new); }

  static Map<String, Object> json(Move m) { var o = new LinkedHashMap<String, Object>(); o.put("uci", m.uci); o.put("san", m.san); o.put("fen", m.fen); o.put("left", m.left); return o; }
  static final String[] SIDES = {"white", "black"};

  /** Ce que tout le monde voit, sans la liste des coups. */
  Map<String, Object> view(Instant now, java.util.function.Predicate<Long> online) {
    var o = new LinkedHashMap<String, Object>();
    o.put("id", id);
    for (int s = 0; s < 2; s++) {
      var p = new LinkedHashMap<String, Object>();
      p.put("id", players[s]); p.put("name", names[s]); p.put("computer", level != null && players[s] == null && owner == null);
      p.put("rating", ownRating[s]); p.put("gain", gains[s]); p.put("online", players[s] == null || online.test(players[s])); p.put("left", timed() ? Math.max(0, left(s, now)) : null);
      o.put(SIDES[s], p);
    }
    o.put("level", level); o.put("minutes", minutes); o.put("increment", increment); o.put("pace", pace); o.put("rated", rated); o.put("start", start);
    o.put("status", status); o.put("reason", reason); o.put("running", running()); o.put("turn", SIDES[board.turn]); o.put("count", moves.size());
    o.put("offer", offer < 0 ? null : SIDES[offer]); o.put("again", again < 0 ? null : SIDES[again]); o.put("rematch", rematch);
    o.put("legal", playing() ? Arrays.stream(board.legal()).mapToObj(Board::uci).toList() : List.of());
    o.put("check", board.check()); o.put("claimable", playing() && claimable());
    o.put("opening", opening); o.put("created", created.toEpochMilli()); o.put("ended", ended == null ? null : ended.toEpochMilli());
    o.put("owner", owner); o.put("analysing", analysing); o.put("analysed", analysis != null);
    return o;
  }
}
