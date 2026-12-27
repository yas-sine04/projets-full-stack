package fr.roque;

import com.fasterxml.jackson.databind.ObjectMapper;
import fr.roque.engine.Engines;
import fr.roque.play.Games;
import fr.roque.play.Hub;
import fr.roque.play.Players;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;

/** Un petit club imaginaire. Ses parties, jouées par le moteur à différents niveaux, repassent par les vraies règles, à une horloge accélérée. */
final class Demo {
  static final String PASSWORD = "demo-roque-2026";
  private static final class Past extends Clock {
    Instant now;
    Past(Instant now) { this.now = now; }
    @Override public Instant instant() { return now; }
    @Override public ZoneId getZone() { return ZoneOffset.UTC; }
    @Override public Clock withZone(ZoneId z) { return this; }
  }
  private Demo() {}

  static void fill(Db db, Clock clock, Engines engines, ObjectMapper json) {
    if (db.one("SELECT 1 FROM players WHERE lower(name) = 'inès'", r -> 1) != null) return;
    String text;
    try (var in = Demo.class.getResourceAsStream("/demo.txt")) { text = new String(in.readAllBytes(), StandardCharsets.UTF_8); } catch (IOException e) { throw new UncheckedIOException(e); }
    var lines = text.lines().filter(l -> !l.isBlank()).toList();
    var past = new Past(clock.instant().minus(Duration.ofDays(45)));
    var random = new Random(8);
    var players = new Players(db, past);
    Map<String, Players.Player> people = new LinkedHashMap<>();
    try (var games = new Games(db, past, new Hub(json), players, engines, json)) {
      var gap = Duration.ofDays(44).dividedBy(lines.size());
      var hers = new java.util.ArrayList<String>();
      for (var l : lines) {
        // blancs|noirs|minutes|incrément|résultat|coups
        var p = l.split("\\|");
        var white = people.computeIfAbsent(p[0], n -> players.join(n, PASSWORD, null, n));
        var black = people.computeIfAbsent(p[1], n -> players.join(n, PASSWORD, null, n));
        var begun = past.now;
        double minutes = Double.parseDouble(p[2]);
        var id = games.start(white, black, null, new Games.Setting(minutes, Integer.parseInt(p[3]), true), fr.roque.chess.Board.START);
        var moves = p[5].split(" ");
        for (int i = 0; i < moves.length; i++) {
          past.now = past.now.plusMillis((long) (minutes * 60_000 / 45 * (0.1 + 0.8 * random.nextDouble() * (i < 12 ? 0.3 : 1)))).plusMillis(Integer.parseInt(p[3]) * 500L);
          games.move(id, (i % 2 == 0 ? white : black).id(), i, moves[i]);
        }
        if (p[4].equals("draw")) { games.act(id, white.id(), "draw"); if (db.one("SELECT 1 FROM games WHERE id = ? AND status = 'playing'", r -> 1, id) != null) games.act(id, black.id(), "draw"); }
        else if (p[4].equals("resign")) games.act(id, (moves.length % 2 == 0 ? white : black).id(), "resign");
        if (white.name().equals("Inès") || black.name().equals("Inès")) hers.add(id);
        past.now = begun.plus(gap);
      }
      games.bring(people.get("Inès"), """
          [Event "Opéra de Paris"]
          [Date "1858.??.??"]
          [White "Paul Morphy"]
          [Black "Duc de Brunswick et comte Isouard"]
          [Result "1-0"]

          1. e4 e5 2. Nf3 d6 3. d4 Bg4 4. dxe5 Bxf3 5. Qxf3 dxe5 6. Bc4 Nf6 7. Qb3 Qe7 8. Nc3 c6 9. Bg5 b5 10. Nxb5 cxb5
          11. Bxb5+ Nbd7 12. O-O-O Rd8 13. Rxd7 Rxd7 14. Rd1 Qe6 15. Bxd7+ Nxd7 16. Qb8+ Nxb8 17. Rd8# 1-0""", null);
      db.run("UPDATE players SET created = ?", clock.instant().minus(Duration.ofDays(46)));
      // Ses dernières parties seront relues dès l'ouverture, après toute autre demande : Inès a ainsi quelques exercices.
      for (var id : hers.reversed().subList(0, 4)) db.run("UPDATE games SET analysing = now() + interval '1 year' WHERE id = ?", id);
    }
  }
}
