package fr.roque.play;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import fr.roque.Db;
import fr.roque.chess.Board;
import fr.roque.chess.San;
import fr.roque.engine.Engines;
import fr.roque.engine.Search;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;
import org.slf4j.LoggerFactory;

/** Relit les parties finies avec le moteur, et en tire des exercices. La file est en base : un arrêt ne perd pas une demande. */
public final class Analyst implements AutoCloseable {
  private static final int NODES = 250_000;
  /** Ce qu'un coup fait perdre, en points de pourcentage de chances de gain. */
  private static final double SLIP = 10, MISTAKE = 20, BLUNDER = 30;
  private static final int[] DAYS = {1, 3, 7, 21, 60};

  private final Db db;
  private final Clock clock;
  private final Hub hub;
  private final Games games;
  private final Engines engines;
  private final ObjectMapper json;
  private final Semaphore wake = new Semaphore(0);
  private final Thread worker;
  private final Search search = new Search(19);
  private volatile boolean closed;

  public Analyst(Db db, Clock clock, Hub hub, Games games, Engines engines, ObjectMapper json) {
    this.db = db; this.clock = clock; this.hub = hub; this.games = games; this.engines = engines; this.json = json;
    worker = Thread.ofPlatform().daemon().name("analyse").priority(Thread.MIN_PRIORITY).start(this::run);
  }
  @Override public void close() { closed = true; search.stop = true; worker.interrupt(); try { worker.join(2000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } }

  public void ask(String id) {
    if (games.script(id).playing()) throw Problem.late("On n'analyse pas une partie en cours.");
    if (db.run("UPDATE games SET analysing = ? WHERE id = ? AND analysis IS NULL AND analysing IS NULL AND plies > 0", clock.instant(), id) > 0) { games.analysed(id, null, true); wake.release(); }
  }
  private void run() {
    while (!closed) try {
      var id = db.one("SELECT id FROM games WHERE analysing IS NOT NULL ORDER BY analysing LIMIT 1", r -> r.getString(1));
      if (id == null) { wake.tryAcquire(20, java.util.concurrent.TimeUnit.SECONDS); continue; }
      analyse(id);
    } catch (InterruptedException e) { return; }
    catch (RuntimeException e) {
      if (closed) return;
      LoggerFactory.getLogger(Analyst.class).error("Analyse interrompue", e);
      try { Thread.sleep(3000); } catch (InterruptedException x) { return; }
    }
  }

  /** Les chances de gain, de 0 à 100, pour une avance en centièmes de pion. Courbe ajustée par Lichess sur de vraies parties. */
  static double chances(int score) { return 100 / (1 + Math.exp(-0.00368208 * Math.clamp(score, -1000, 1000))); }

  private void analyse(String id) {
    var g = games.script(id);
    var b = new Board(g.start());
    var results = new ArrayList<Search.Result>();
    search.forget();
    for (int i = 0; i <= g.moves().size(); i++) {
      results.add(b.end() == null ? search.best(b, 40, NODES, 0, null) : new Search.Result(b.end() == Board.End.MATE ? -Search.MATE : 0, 0, 0, List.of()));
      if (closed) return;
      if (i < g.moves().size()) b.make(g.moves().get(i));
      if (i % 4 == 0) hub.tell("game:" + id, "analysing", Map.of("game", id, "done", i, "total", g.moves().size()));
    }
    var evals = new ArrayList<Map<String, Object>>();
    var counts = new int[2][3];
    var accuracy = new double[2];
    var played = new int[2];
    b = new Board(g.start());
    var lessons = new ArrayList<Object[]>();
    for (int i = 0; i < results.size(); i++) {
      var r = results.get(i);
      var o = score(r, b.turn);
      var line = line(b, r.moves(), 8);
      o.put("best", r.moves().isEmpty() ? null : Board.uci(r.best())); o.put("line", line);
      if (i < g.moves().size()) {
        int side = b.turn, move = g.moves().get(i);
        double before = chances(r.score()), after = 100 - chances(results.get(i + 1).score()), lost = move == r.best() ? 0 : Math.max(0, before - after);
        accuracy[side] += Math.clamp(103.1668 * Math.exp(-0.04354 * lost) - 3.1669, 0, 100);
        played[side]++;
        int kind = lost >= BLUNDER ? 2 : lost >= MISTAKE ? 1 : lost >= SLIP ? 0 : -1;
        if (kind >= 0) { counts[side][kind]++; o.put("judgment", List.of("slip", "mistake", "blunder").get(kind)); }
        var who = side == Board.WHITE ? g.white() : g.black();
        // Un exercice : une vraie faute, dans une position qui n'était pas déjà perdue.
        if (kind >= 1 && who != null && before >= 25) lessons.add(new Object[] {who, id, i, b.fen(), San.write(b, move), Board.uci(r.best()), String.join(" ", line), Math.clamp(r.score(), -Search.MATE, Search.MATE)});
        b.make(move);
      }
      evals.add(o);
    }
    var a = new LinkedHashMap<String, Object>();
    a.put("evals", evals);
    for (int s = 0; s < 2; s++) a.put(Live.SIDES[s], Map.of("accuracy", played[s] == 0 ? 100 : Math.round(accuracy[s] / played[s]), "slips", counts[s][0], "mistakes", counts[s][1], "blunders", counts[s][2]));
    String text;
    try { text = json.writeValueAsString(a); } catch (JsonProcessingException e) { throw new IllegalStateException(e); }
    db.tx(t -> {
      for (var l : lessons) t.run("INSERT INTO exercises (player, game, ply, fen, played, best, line, score, due) SELECT p.id, ?, ?, ?, ?, ?, ?, ?, ? FROM players p WHERE p.id = ? AND p.password IS NOT NULL ON CONFLICT DO NOTHING", l[1], l[2], l[3], l[4], l[5], l[6], l[7], clock.instant(), l[0]);
      return t.run("UPDATE games SET analysis = ?::jsonb, analysing = NULL WHERE id = ?", text, id);
    });
    games.analysed(id, text, false);
    hub.tell("game:" + id, "analysed", Map.of("game", id));
  }
  /** Du point de vue des blancs, comme partout dans les échecs. */
  private static LinkedHashMap<String, Object> score(Search.Result r, int turn) {
    var o = new LinkedHashMap<String, Object>();
    int sign = turn == Board.WHITE ? 1 : -1;
    if (Math.abs(r.score()) > Search.NEAR_MATE) { o.put("mate", r.mate() * sign); o.put("winner", r.score() * sign > 0 ? "white" : "black"); } else o.put("cp", r.score() * sign);
    return o;
  }
  private static List<String> line(Board from, List<Integer> moves, int max) {
    var b = from.copy();
    var out = new ArrayList<String>();
    for (int m : moves.subList(0, Math.min(max, moves.size()))) { out.add(San.write(b, m)); b.make(m); }
    return out;
  }

  /** L'avis du moteur sur une position quelconque. */
  public Map<String, Object> judge(String fen) {
    var b = board(fen);
    if (b.end() != null) return Map.of("line", List.of());
    var r = engines.use(4000, s -> s.best(b, 40, 1_500_000, 1500, null));
    if (r == null) throw new Problem(503, "BUSY", "Le moteur est très demandé. Réessayez dans un instant.");
    var o = score(r, b.turn);
    o.put("depth", r.depth()); o.put("best", Board.uci(r.best())); o.put("line", line(b, r.moves(), 10));
    return o;
  }
  public static Board board(String fen) { try { return new Board(fen == null ? "" : fen); } catch (IllegalArgumentException e) { throw Problem.bad(e.getMessage() + "."); } }

  /** Les coups possibles d'une position, et ce qui y a été joué au club. */
  public Map<String, Object> position(String fen) {
    var b = board(fen);
    var legal = new ArrayList<Map<String, String>>();
    for (int m : b.legal()) { var san = San.write(b, m); b.make(m); legal.add(Map.of("uci", Board.uci(m), "san", san, "fen", b.fen())); b.unmake(m); }
    var o = new LinkedHashMap<String, Object>();
    o.put("fen", b.fen()); o.put("turn", Live.SIDES[b.turn]); o.put("check", b.check()); o.put("end", b.end()); o.put("legal", legal); o.put("opening", Openings.of(b));
    o.put("played", db.list("SELECT move, count(*) AS n, count(*) FILTER (WHERE result = 1) AS white, count(*) FILTER (WHERE result = 0) AS draw, count(*) FILTER (WHERE result = -1) AS black FROM positions WHERE hash = ? GROUP BY move ORDER BY n DESC, move LIMIT 12", r -> Map.of("uci", r.getString("move"), "games", r.getInt("n"), "white", r.getInt("white"), "draw", r.getInt("draw"), "black", r.getInt("black")), Games.key(b)));
    return o;
  }

  // Exercices

  public Map<String, Object> next(long player) {
    var now = clock.instant();
    var counts = db.one("SELECT count(*) FILTER (WHERE due <= ?) AS due, count(*) AS total, min(due) FILTER (WHERE due > ?) AS next, count(*) FILTER (WHERE streak >= 3) AS known FROM exercises WHERE player = ?", r -> { var m = new LinkedHashMap<String, Object>(); m.put("due", r.getInt("due")); m.put("total", r.getInt("total")); m.put("known", r.getInt("known")); var n = Db.instant(r, "next"); m.put("next", n == null ? null : n.toEpochMilli()); return m; }, now, now, player);
    counts.put("exercise", db.one("SELECT e.*, g.white_name, g.black_name, g.created AS day FROM exercises e JOIN games g ON g.id = e.game WHERE e.player = ? AND e.due <= ? ORDER BY e.due, e.id LIMIT 1", r -> {
      var b = new Board(r.getString("fen"));
      var m = new LinkedHashMap<String, Object>();
      m.put("id", r.getLong("id")); m.put("game", r.getString("game")); m.put("ply", r.getInt("ply")); m.put("fen", r.getString("fen")); m.put("played", r.getString("played")); m.put("turn", Live.SIDES[b.turn]); m.put("check", b.check());
      m.put("white", r.getString("white_name")); m.put("black", r.getString("black_name")); m.put("day", Db.instant(r, "day").toEpochMilli()); m.put("streak", r.getInt("streak"));
      return m;
    }, player, now));
    return counts;
  }
  /** move : le coup proposé, ou null pour voir la solution. Un autre coup presque aussi bon que celui du moteur est accepté. */
  public Map<String, Object> answer(long player, long id, String move) {
    record Exercise(String fen, String best, String line, int score, int streak) {}
    var e = db.one("SELECT * FROM exercises WHERE id = ? AND player = ?", r -> new Exercise(r.getString("fen"), r.getString("best"), r.getString("line"), r.getInt("score"), r.getInt("streak")), id, player);
    if (e == null) throw Problem.missing("Cet exercice n'existe plus.");
    var b = new Board(e.fen);
    boolean right = e.best.equals(move);
    if (move != null && !right) {
      int m = b.move(move);
      if (m == 0) throw Problem.bad("Ce coup n'est pas permis.");
      b.make(m);
      var end = b.end();
      Integer score = end != null ? end == Board.End.MATE ? Search.MATE : 0 : engines.use(5000, s -> -s.best(b, 40, 500_000, 0, null).score());
      if (score == null) throw new Problem(503, "BUSY", "Le moteur est très demandé. Réessayez dans un instant.");
      right = chances(e.score) - chances(score) < 5;
    }
    int streak = right ? e.streak + 1 : 0;
    db.run("UPDATE exercises SET streak = ?, due = ? WHERE id = ?", streak, clock.instant().plus(right ? Duration.ofDays(DAYS[Math.min(streak, DAYS.length) - 1]) : Duration.ofMinutes(10)), id);
    return Map.of("right", right, "best", e.best, "line", List.of(e.line.split(" ")), "days", right ? DAYS[Math.min(streak, DAYS.length) - 1] : 0);
  }
}
