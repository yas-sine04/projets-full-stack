package fr.roque.play;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import fr.roque.Db;
import fr.roque.chess.Board;
import fr.roque.chess.Pgn;
import fr.roque.engine.Engines;
import fr.roque.engine.Search;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import org.slf4j.LoggerFactory;

/**
 * Les parties en cours. Un coup est enregistré avant d'être annoncé : après un arrêt brutal, tout ce que les gens ont vu existe encore.
 * Le serveur tient les pendules ; les pages ne font que les afficher.
 */
public final class Games implements AutoCloseable {
  public record Setting(Double minutes, Integer increment, boolean rated) {
    public Setting {
      if ((minutes == null) != (increment == null)) throw Problem.bad("Cadence incomplète.");
      if (minutes != null && (!(minutes >= 0.25 && minutes <= 180) || minutes * 4 != Math.rint(minutes * 4) || increment < 0 || increment > 180)) throw Problem.bad("De 15 secondes à 180 minutes, et jusqu'à 180 secondes par coup.");
      if (minutes == null && rated) throw Problem.bad("Une partie sans pendule ne compte pas pour le classement.");
    }
    /** D'après la durée probable d'une partie de quarante coups. */
    public String pace() { if (minutes == null) return null; double s = minutes * 60 + 40 * increment; return s < 180 ? "bullet" : s < 480 ? "blitz" : "rapide"; }
  }
  private static final long FIRST_MOVE = 60_000, AWAY = 45_000;
  private static final int EXPLORED = 24;

  private final Db db;
  private final Clock clock;
  private final Hub hub;
  private final Players players;
  private final Engines engines;
  private final ObjectMapper json;
  private final Map<String, Live> live = new ConcurrentHashMap<>();
  private final Map<Long, Long> away = new ConcurrentHashMap<>();
  private final ScheduledExecutorService alarms = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("pendules").factory());
  // De vrais fils : on attend la base en tenant un verrou, ce que les fils virtuels de Java 21 supportent mal.
  private final ExecutorService work = Executors.newFixedThreadPool(16, Thread.ofPlatform().daemon().name("parties-", 0).factory());
  private final ExecutorService thinkers = Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors(), Thread.ofPlatform().daemon().name("ordinateur-", 0).factory());
  /** Combien de temps l'ordinateur fait semblant de réfléchir. Zéro dans les essais. */
  public volatile int politeness = 700;
  private volatile boolean closed;

  public Games(Db db, Clock clock, Hub hub, Players players, Engines engines, ObjectMapper json) {
    this.db = db; this.clock = clock; this.hub = hub; this.players = players; this.engines = engines; this.json = json;
    // Reprise : le temps de l'arrêt n'est retiré à personne.
    for (var g : db.list("SELECT * FROM games WHERE status = 'playing'", Live::new)) {
      g.turnAt = clock.instant();
      live.put(g.id, g);
      synchronized (g) { plan(g); }
    }
    hub.onPresence(p -> {
      if (hub.online(p)) away.remove(p); else away.put(p, clock.millis());
      for (var g : live.values()) if (g.side(p) >= 0 && g.playing()) tell(g);
    });
    alarms.scheduleWithFixedDelay(() -> {
      var old = clock.instant().minus(Duration.ofMinutes(10));
      live.values().removeIf(g -> !g.playing() && g.ended != null && g.ended.isBefore(old));
      away.values().removeIf(t -> t < clock.millis() - 86_400_000);
    }, 1, 1, TimeUnit.MINUTES);
  }
  @Override public void close() { closed = true; alarms.shutdownNow(); thinkers.shutdownNow(); work.shutdownNow(); }

  private Live find(String id) {
    var g = live.get(id);
    if (g == null) g = db.one("SELECT * FROM games WHERE id = ?", Live::new, id);
    if (g == null) throw Problem.missing("Cette partie n'existe pas.");
    return g;
  }
  private boolean online(Long player) { return player != null && hub.online(player); }

  // Commencer

  /** white, black : null pour l'ordinateur. */
  public String start(Players.Player white, Players.Player black, Integer level, Setting s, String fen) {
    if (white != null && black != null && white.id() == black.id()) throw Problem.bad("On ne joue pas contre soi-même.");
    boolean rated = s.rated && white != null && black != null && !white.guest() && !black.guest() && fen.equals(Board.START);
    Board b;
    try { b = new Board(fen); } catch (IllegalArgumentException e) { throw Problem.bad(e.getMessage() + "."); }
    if (b.end() != null) throw Problem.bad("Dans cette position, la partie est déjà finie.");
    var id = Players.newId();
    var computer = level == null ? null : "Ordinateur, niveau " + level;
    var pace = s.pace();
    var g = db.tx(t -> {
      var ratings = new Integer[2];
      if (pace != null) { if (white != null && !white.guest()) ratings[0] = (int) Math.round(players.rating(t, white.id(), pace).rating()); if (black != null && !black.guest()) ratings[1] = (int) Math.round(players.rating(t, black.id(), pace).rating()); }
      Long ms = s.minutes == null ? null : Math.round(s.minutes * 60_000);
      return t.one("INSERT INTO games (id, white, black, white_name, black_name, level, minutes, increment, pace, rated, start, white_ms, black_ms, turn_at, white_rating, black_rating, created) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?) RETURNING *", Live::new,
          id, white == null ? null : white.id(), black == null ? null : black.id(), white == null ? computer : white.name(), black == null ? computer : black.name(), level, s.minutes, s.increment, pace, rated, b.fen(), ms, ms, clock.instant(), ratings[0], ratings[1], clock.instant());
    });
    live.put(id, g);
    synchronized (g) { plan(g); }
    for (var p : g.players) if (p != null) hub.tell(p, "start", Map.of("game", id));
    return id;
  }

  // Jouer

  /** ply : combien de coups la page connaissait. Le même coup envoyé deux fois, après une coupure, n'est joué qu'une fois. */
  public void move(String id, long player, int ply, String uci) {
    var g = find(id);
    synchronized (g) {
      int side = member(g, player);
      if (ply >= 0 && ply < g.moves.size() && g.moves.get(ply).uci().equals(uci)) return;
      check(g);
      if (!g.playing()) throw Problem.late("La partie est finie.");
      if (ply != g.moves.size() || g.board.turn != side) throw Problem.late("Ce n'est pas à vous de jouer.");
      int m = g.board.move(uci);
      if (m == 0) throw Problem.bad("Ce coup n'est pas permis.");
      play(g, m);
    }
  }
  /** Le verrou est tenu, le coup est légal. */
  private void play(Live g, int move) {
    int side = g.board.turn;
    var now = clock.instant();
    if (g.running()) g.left[side] = g.left(side, now) + g.increment * 1000L;
    g.add(move, g.timed() ? (int) g.left[side] : null);
    g.turnAt = now;
    if (g.offer == 1 - side) g.offer = -1;
    var end = g.board.end();
    if (end != null) { finish(g, end == Board.End.MATE ? Live.SIDES[side] : "draw", switch (end) { case MATE -> "mate"; case STALEMATE -> "stalemate"; case MATERIAL -> "material"; case SEVENTY_FIVE -> "seventyfive"; case FIVEFOLD -> "repetition"; }); return; }
    save(g);
    plan(g);
    tell(g);
  }
  private void save(Live g) {
    try {
      db.run("UPDATE games SET moves = ?, plies = ?, clocks = ?, white_ms = ?, black_ms = ?, turn_at = ?, draw_offer = ?, eco = ?, opening = ? WHERE id = ?", g.uci(), g.moves.size(), g.clocks(), g.timed() ? g.left[0] : null, g.timed() ? g.left[1] : null, g.turnAt, g.offer < 0 ? null : g.offer, g.opening == null ? null : g.opening.eco(), g.opening == null ? null : g.opening.name(), g.id);
    } catch (RuntimeException e) { throw forget(g, e); }
  }
  /** La base a refusé : la mémoire est en avance sur elle, on repart de ce qu'elle contient. */
  private RuntimeException forget(Live g, RuntimeException e) {
    live.remove(g.id, g);
    if (g.alarm != null) g.alarm.cancel(false);
    revive(g.id);
    return e;
  }
  private void revive(String id) {
    if (closed) return;
    alarms.schedule(() -> work.submit(() -> {
      try {
        var g = db.one("SELECT * FROM games WHERE id = ? AND status = 'playing'", Live::new, id);
        if (g != null && live.putIfAbsent(id, g) == null) synchronized (g) { g.turnAt = clock.instant(); plan(g); tell(g); }
      } catch (RuntimeException e) { LoggerFactory.getLogger(Games.class).warn("Partie {} pas encore reprise : {}", id, e.getMessage()); revive(id); }
    }), 1, TimeUnit.SECONDS);
  }

  private int member(Live g, long player) { int s = g.side(player); if (s < 0 || g.owner != null) throw new Problem(403, "SPECTATOR", "Vous ne jouez pas cette partie."); return s; }

  public void act(String id, long player, String action) {
    var g = find(id);
    synchronized (g) {
      int side = member(g, player);
      if (action.equals("rematch")) { rematch(g, side); return; }
      check(g);
      if (!g.playing()) throw Problem.late("La partie est finie.");
      switch (action) {
        case "resign" -> { if (g.moves.size() < 2) finish(g, "aborted", "aborted"); else finish(g, Live.SIDES[1 - side], "resign"); }
        case "abort" -> { if (g.moves.size() >= 2) throw Problem.bad("La partie est commencée : il faut jouer, ou abandonner."); finish(g, "aborted", "aborted"); }
        case "draw" -> {
          if (g.claimable()) finish(g, "draw", g.board.repetitions() >= 3 ? "repetition" : "fifty");
          else if (g.offer == 1 - side) finish(g, "draw", "agreement");
          else if (g.moves.size() < 2) throw Problem.bad("Jouez d'abord un coup.");
          else if (g.level != null) askComputer(g, side);
          else { g.offer = side; save(g); tell(g); }
        }
        case "decline" -> { if (g.offer == 1 - side) { g.offer = -1; save(g); tell(g); } }
        case "takeback" -> {
          if (g.level == null) throw Problem.bad("On ne reprend un coup que contre l'ordinateur.");
          int n = g.board.turn == side ? 2 : 1;
          if (g.moves.size() < n) throw Problem.bad("Il n'y a rien à reprendre.");
          g.back(n);
          g.turnAt = clock.instant();
          save(g); plan(g); tell(g);
        }
        case "claim" -> {
          var other = g.players[1 - side];
          var since = other == null ? null : away.get(other);
          if (since == null || hub.online(other) || clock.millis() - since < AWAY) throw Problem.bad("Votre adversaire est encore là.");
          finish(g, g.board.cannotWin(side) ? "draw" : Live.SIDES[side], "away");
        }
        default -> throw Problem.bad("Action inconnue.");
      }
    }
  }
  private void askComputer(Live g, int side) {
    var b = g.board.copy();
    int count = g.moves.size(), sign = b.turn == side ? -1 : 1;
    var r = count < 40 ? null : engines.use(3000, s -> s.best(b, 12, 150_000, 0, null));
    if (r != null && r.score() * sign <= 20) finish(g, "draw", "agreement");
    else throw Problem.bad("L'ordinateur préfère continuer.");
  }
  private void rematch(Live g, int side) {
    if (g.playing()) throw Problem.late("La partie n'est pas finie.");
    if (g.rematch != null) return;
    if (g.level == null && g.again != 1 - side) {
      live.putIfAbsent(g.id, g);
      if (g.ended.isBefore(clock.instant().minus(Duration.ofMinutes(9)))) throw Problem.late("La partie est finie depuis trop longtemps. Lancez un défi.");
      g.again = side;
      tell(g);
      return;
    }
    var white = g.players[1] == null ? null : players.get(g.players[1]);
    var black = g.players[0] == null ? null : players.get(g.players[0]);
    g.rematch = start(white, black, g.level, new Setting(g.minutes, g.increment, g.rated), g.start);
    db.run("UPDATE games SET rematch = ? WHERE id = ?", g.rematch, g.id);
    tell(g);
  }

  // Finir

  private void finish(Live g, String status, String reason) {
    var now = clock.instant();
    if (g.running()) g.left[g.board.turn] = Math.max(0, g.left(g.board.turn, now));
    var gains = new Integer[2];
    try { db.tx(t -> {
      if (g.rated && !status.equals("aborted") && g.moves.size() >= 2) {
        // Toujours dans le même ordre, pour que deux fins simultanées ne s'attendent pas l'une l'autre.
        t.list("SELECT 1 FROM players WHERE id IN (?, ?) ORDER BY id FOR UPDATE", r -> 1, g.players[0], g.players[1]);
        var before = new Glicko[] {players.rating(t, g.players[0], g.pace), players.rating(t, g.players[1], g.pace)};
        double white = status.equals("white") ? 1 : status.equals("black") ? 0 : 0.5;
        for (int s = 0; s < 2; s++) {
          var after = before[s].play(new Glicko.Result(before[1 - s], s == 0 ? white : 1 - white));
          players.save(t, g.players[s], g.pace, after);
          gains[s] = (int) (Math.round(after.rating()) - Math.round(before[s].rating()));
        }
      }
      explore(t, g, status);
      return t.run("UPDATE games SET moves = ?, plies = ?, clocks = ?, white_ms = ?, black_ms = ?, turn_at = NULL, draw_offer = NULL, status = ?, reason = ?, ended = ?, white_gain = ?, black_gain = ?, eco = ?, opening = ? WHERE id = ?", g.uci(), g.moves.size(), g.clocks(), g.timed() ? g.left[0] : null, g.timed() ? g.left[1] : null, status, reason, now, gains[0], gains[1], g.opening == null ? null : g.opening.eco(), g.opening == null ? null : g.opening.name(), g.id);
    }); } catch (RuntimeException e) { throw forget(g, e); }
    g.status = status; g.reason = reason; g.ended = now; g.offer = -1;
    g.gains[0] = gains[0]; g.gains[1] = gains[1];
    if (g.alarm != null) g.alarm.cancel(false);
    tell(g);
    hub.tell("lobby", "ended", Map.of("game", g.id));
  }
  private static void explore(Db.Tx t, Live g, String status) throws SQLException {
    if (status.equals("aborted") || !g.start.equals(Board.START)) return;
    var b = new Board();
    int result = status.equals("white") ? 1 : status.equals("black") ? -1 : 0;
    for (var m : g.moves.subList(0, Math.min(EXPLORED, g.moves.size()))) { t.run("INSERT INTO positions VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING", key(b), m.uci(), g.id, result); b.make(m.move()); }
  }
  /** La position sans ses compteurs. Le hachage interne change d'une version à l'autre : on n'enregistre pas celui-là. */
  static long key(Board b) {
    var f = b.fen();
    long h = 0xcbf29ce484222325L;
    for (int i = 0, spaces = 0; i < f.length(); i++) { if (f.charAt(i) == ' ' && ++spaces == 4) break; h = (h ^ f.charAt(i)) * 0x100000001b3L; }
    return h;
  }

  /** Prépare ce qui doit arriver si rien ne se passe : la chute du drapeau, l'annulation, ou le coup de l'ordinateur. */
  private void plan(Live g) {
    if (g.alarm != null) g.alarm.cancel(false);
    g.alarm = null;
    if (!g.playing() || closed) return;
    if (g.timed()) {
      long wait = g.running() ? g.left(g.board.turn, clock.instant()) : g.turnAt.toEpochMilli() + FIRST_MOVE - clock.millis();
      g.alarm = alarms.schedule(() -> work.submit(() -> { synchronized (g) { if (live.get(g.id) != g) return; check(g); if (g.playing()) plan(g); } }), Math.max(5, wait + 5), TimeUnit.MILLISECONDS);
    }
    if (g.level != null && g.players[g.board.turn] == null) {
      var b = g.board.copy();
      int count = g.moves.size();
      long begun = System.nanoTime(), pause = g.timed() ? Math.min(politeness, g.left[g.board.turn] / 100) : politeness;
      int level = g.timed() && g.left[g.board.turn] < 20_000 ? Math.min(6, g.level) : g.level; // pressé, il réfléchit moins
      thinkers.submit(() -> {
        try {
          Integer m = engines.use(60_000, s -> s.choose(b, level, ThreadLocalRandom.current()));
          long rest = pause - (System.nanoTime() - begun) / 1_000_000;
          alarms.schedule(() -> work.submit(() -> answer(g, b, count, m)), Math.max(0, rest), TimeUnit.MILLISECONDS);
        } catch (RuntimeException e) { if (!closed) LoggerFactory.getLogger(Games.class).error("L'ordinateur n'a pas pu réfléchir dans {}", g.id, e); }
      });
    }
  }
  private void answer(Live g, Board b, int count, Integer m) {
    try {
      synchronized (g) {
        if (live.get(g.id) != g) return;
        check(g);
        if (!g.playing() || g.moves.size() != count || g.board.hash != b.hash) return;
        if (m == null || m == 0) plan(g); else play(g, m);
      }
    } catch (RuntimeException e) { if (!closed) LoggerFactory.getLogger(Games.class).error("L'ordinateur n'a pas pu jouer dans {}", g.id, e); }
  }
  /** Le drapeau est-il tombé ? */
  private void check(Live g) {
    if (!g.playing() || !g.timed()) return;
    var now = clock.instant();
    int side = g.board.turn;
    if (!g.running()) { if (now.toEpochMilli() - g.turnAt.toEpochMilli() >= FIRST_MOVE) finish(g, "aborted", "aborted"); }
    else if (g.left(side, now) <= 0) finish(g, g.board.cannotWin(1 - side) ? "draw" : Live.SIDES[1 - side], "time");
  }

  // Raconter

  private void tell(Live g) {
    synchronized (g) {
      var m = new LinkedHashMap<String, Object>();
      m.put("game", view(g));
      m.put("last", g.moves.isEmpty() ? null : Live.json(g.moves.getLast()));
      hub.tell("game:" + g.id, "game", m);
      if (g.playing()) hub.tell("lobby", "board", Map.of("game", g.id, "fen", g.board.fen(), "last", g.moves.isEmpty() ? "" : g.moves.getLast().uci()));
    }
  }
  private Map<String, Object> view(Live g) {
    var v = g.view(clock.instant(), this::online);
    // Depuis quand l'autre est parti, pour réclamer le gain.
    for (int s = 0; s < 2; s++) if (g.playing() && g.players[s] != null && !hub.online(g.players[s])) { var a = away.computeIfAbsent(g.players[s], k -> clock.millis()); v.put(Live.SIDES[s] + "Away", clock.millis() - a); }
    v.put("claimAfter", AWAY);
    return v;
  }
  public Map<String, Object> read(String id) {
    var g = find(id);
    synchronized (g) {
      check(g);
      var v = view(g);
      v.put("moves", g.moves.stream().map(Live::json).toList());
      try { v.put("analysis", g.analysis == null ? null : json.readTree(g.analysis)); v.put("tags", g.tags == null ? null : json.readTree(g.tags)); } catch (JsonProcessingException e) { throw new IllegalStateException(e); }
      return v;
    }
  }
  public void analysed(String id, String analysis, boolean analysing) {
    var g = live.get(id);
    if (g != null) synchronized (g) { if (analysis != null) g.analysis = analysis; g.analysing = analysing; }
  }
  public record Script(String id, String start, List<Integer> moves, Long white, Long black, boolean playing) {}
  public Script script(String id) { var g = find(id); synchronized (g) { return new Script(id, g.start, g.moves.stream().map(Live.Move::move).toList(), g.players[0], g.players[1], g.playing()); } }

  /** Les parties que l'on peut regarder, les plus fortes d'abord. */
  public List<Map<String, Object>> watchable() {
    var out = new ArrayList<Map<String, Object>>();
    for (var g : live.values()) synchronized (g) { if (g.playing() && g.level == null && g.moves.size() >= 2) out.add(card(g)); }
    out.sort(java.util.Comparator.comparingInt(m -> -(int) m.get("strength")));
    return out.subList(0, Math.min(12, out.size()));
  }
  public List<Map<String, Object>> playing(long player) {
    var out = new ArrayList<Map<String, Object>>();
    for (var g : live.values()) synchronized (g) { if (g.playing() && g.side(player) >= 0) { var c = card(g); c.put("yours", g.board.turn == g.side(player)); out.add(c); } }
    return out;
  }
  public boolean busy(long player) { return live.values().stream().anyMatch(g -> g.playing() && g.timed() && g.side(player) >= 0); }
  private static Map<String, Object> card(Live g) {
    var m = new LinkedHashMap<String, Object>();
    m.put("id", g.id); m.put("white", g.names[0]); m.put("black", g.names[1]); m.put("whiteId", g.players[0]); m.put("blackId", g.players[1]); m.put("whiteRating", g.ownRating[0]); m.put("blackRating", g.ownRating[1]);
    m.put("minutes", g.minutes); m.put("increment", g.increment); m.put("fen", g.board.fen()); m.put("last", g.moves.isEmpty() ? "" : g.moves.getLast().uci());
    m.put("strength", (g.ownRating[0] == null ? 0 : g.ownRating[0]) + (g.ownRating[1] == null ? 0 : g.ownRating[1]));
    return m;
  }

  // Le format d'échange

  public static final Map<String, String> RESULTS = Map.of("white", "1-0", "black", "0-1", "draw", "1/2-1/2");
  public String pgn(String id) {
    var g = find(id);
    synchronized (g) {
      Map<String, String> tags = new LinkedHashMap<>();
      try { if (g.tags != null) for (var e : json.readTree(g.tags).properties()) tags.put(e.getKey(), e.getValue().asText()); } catch (JsonProcessingException e) { throw new IllegalStateException(e); }
      if (g.owner == null) {
        var day = g.created.atOffset(ZoneOffset.UTC);
        tags.put("Event", (g.rated ? "Partie classée" : "Partie amicale") + (g.pace == null ? "" : ", " + g.pace)); tags.put("Site", "Roque, partie " + g.id);
        tags.put("Date", String.format("%04d.%02d.%02d", day.getYear(), day.getMonthValue(), day.getDayOfMonth())); tags.put("Round", "-");
        tags.put("White", g.names[0]); tags.put("Black", g.names[1]); tags.put("Result", RESULTS.getOrDefault(g.status, "*"));
        if (g.ownRating[0] != null) tags.put("WhiteElo", g.ownRating[0].toString());
        if (g.ownRating[1] != null) tags.put("BlackElo", g.ownRating[1].toString());
        tags.put("TimeControl", g.minutes == null ? "-" : Math.round(g.minutes * 60) + "+" + g.increment);
        if (g.opening != null) { tags.put("ECO", g.opening.eco()); tags.put("Opening", g.opening.name()); }
      }
      var comments = new ArrayList<String>();
      for (var m : g.moves) comments.add(m.left() == null ? null : String.format("[%%clk %d:%02d:%02d]", m.left() / 3_600_000, m.left() / 60_000 % 60, m.left() / 1000 % 60));
      return Pgn.write(tags, g.start, g.moves.stream().map(Live.Move::move).toList(), comments, tags.getOrDefault("Result", "*"));
    }
  }
  /** side : le camp de la personne dans cette partie, ou null. */
  public String bring(Players.Player owner, String text, String side) {
    if (text == null || text.length() > 200_000) throw Problem.bad("Ce texte est trop long.");
    Pgn.Game p;
    try { p = Pgn.read(text); } catch (IllegalArgumentException e) { throw Problem.bad(e.getMessage() + "."); }
    if (p.moves().isEmpty()) throw Problem.bad("Il n'y a pas de coup dans ce texte.");
    var id = Players.newId();
    var b = new Board(p.fen());
    Openings.Opening opening = null;
    var ucis = new ArrayList<String>();
    for (int m : p.moves()) { ucis.add(Board.uci(m)); b.make(m); var o = Openings.of(b); if (o != null) opening = o; }
    var tags = new LinkedHashMap<String, String>();
    p.tags().forEach((k, v) -> { if (tags.size() < 40 && !k.matches("FEN|SetUp")) tags.put(k, v.length() > 200 ? v.substring(0, 200) : v); });
    tags.put("Result", p.result()); // il n'est parfois écrit qu'à la fin des coups
    var result = RESULTS.entrySet().stream().filter(e -> e.getValue().equals(p.result())).map(Map.Entry::getKey).findFirst().orElse("other");
    try {
      db.run("INSERT INTO games (id, white, black, white_name, black_name, start, moves, plies, status, reason, eco, opening, owner, tags, created, ended) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'imported', ?, ?, ?, ?::json, ?, ?)", id, "white".equals(side) ? owner.id() : null, "black".equals(side) ? owner.id() : null, name(tags.get("White")), name(tags.get("Black")), b(p.fen()), String.join(" ", ucis), ucis.size(), result, opening == null ? null : opening.eco(), opening == null ? null : opening.name(), owner.id(), json.writeValueAsString(tags), clock.instant(), clock.instant());
    } catch (JsonProcessingException e) { throw new IllegalStateException(e); }
    return id;
  }
  private static String b(String fen) { return new Board(fen).fen(); }
  private static String name(String n) { return n == null || n.isBlank() || n.equals("?") ? "Inconnu" : n.length() > 60 ? n.substring(0, 60) : n; }
}
