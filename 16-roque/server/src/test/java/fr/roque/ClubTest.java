package fr.roque;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import com.fasterxml.jackson.databind.ObjectMapper;
import fr.roque.chess.Board;
import fr.roque.chess.Pgn;
import fr.roque.engine.Engines;
import fr.roque.play.Analyst;
import fr.roque.play.Games;
import fr.roque.play.Glicko;
import fr.roque.play.Hub;
import fr.roque.play.Lobby;
import fr.roque.play.Openings;
import fr.roque.play.Players;
import fr.roque.play.Players.Player;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** La vie du club, sur un vrai PostgreSQL et avec une horloge que l'on avance à la main. */
class ClubTest {
  static final class Watch extends Clock {
    volatile Instant now = Instant.parse("2026-03-02T18:00:00Z");
    void pass(long millis) { now = now.plusMillis(millis); }
    @Override public Instant instant() { return now; }
    @Override public ZoneId getZone() { return ZoneOffset.UTC; }
    @Override public Clock withZone(ZoneId z) { return this; }
  }
  static TestDatabase base;
  static Db db;
  static final Engines ENGINES = new Engines(2, 16);
  static final ObjectMapper JSON = new ObjectMapper();
  static int count;
  Watch clock;
  Hub hub;
  Players players;
  Games games;
  Lobby lobby;
  Player ada, bob;

  @BeforeAll static void open() { base = new TestDatabase(); db = new Db(base.url(), base.user[0], base.user[1]); }
  @AfterAll static void shut() { db.close(); base.close(); }
  @BeforeEach void prepare() { clock = new Watch(); start(); ada = member("Ada"); bob = member("Bob"); }
  @AfterEach void stop() { games.close(); }
  void start() { hub = new Hub(JSON); players = new Players(db, clock); games = new Games(db, clock, hub, players, ENGINES, JSON); games.politeness = 0; lobby = new Lobby(db, clock, hub, players, games); }
  Player member(String name) { return players.join(name + " " + ++count, "motdepasse", null, name + count); }

  static final Games.Setting BLITZ = new Games.Setting(3.0, 2, true);
  String game() { return games.start(ada, bob, null, BLITZ, Board.START); }
  void play(String id, String... ucis) { for (var u : ucis) { int n = moves(id).size(); games.move(id, (turn(id).equals("white") ? ada : bob).id(), n, u); } }
  Map<String, Object> read(String id) { return games.read(id); }
  List<?> moves(String id) { return (List<?>) read(id).get("moves"); }
  String turn(String id) { return (String) read(id).get("turn"); }
  long left(String id, String side) { return ((Number) ((Map<?, ?>) read(id).get(side)).get("left")).longValue(); }
  void ended(String id, String status, String reason) { var g = read(id); assertThat(g.get("status") + " " + g.get("reason")).isEqualTo(status + " " + reason); }
  static void until(BooleanSupplier ok) { for (int i = 0; i < 1500; i++) { if (ok.getAsBoolean()) return; try { Thread.sleep(10); } catch (InterruptedException e) { throw new IllegalStateException(e); } } throw new AssertionError("Rien n'est arrivé"); }

  @Test void lesPendulesPartentAuDeuxiemeCoupEtAjoutentLIncrement() {
    var id = game();
    clock.pass(20_000);
    play(id, "e2e4");
    clock.pass(20_000);
    play(id, "e7e5");
    assertThat(left(id, "white")).isEqualTo(180_000);
    clock.pass(7_000);
    assertThat(left(id, "white")).isEqualTo(173_000);
    play(id, "g1f3");
    assertThat(left(id, "white")).isEqualTo(175_000);
    clock.pass(1_500);
    assertThat(left(id, "white")).isEqualTo(175_000);
    assertThat(left(id, "black")).isEqualTo(178_500);
  }
  @Test void leDrapeauTombeEtLesClassementsBougent() {
    var id = game();
    play(id, "e2e4", "e7e5", "g1f3");
    clock.pass(180_000);
    ended(id, "white", "time");
    assertThat(left(id, "black")).isZero();
    assertThatThrownBy(() -> games.move(id, bob.id(), 3, "b8c6")).hasMessage("La partie est finie.");
    var g = read(id);
    int up = (int) ((Map<?, ?>) g.get("white")).get("gain"), down = (int) ((Map<?, ?>) g.get("black")).get("gain");
    assertThat(up).isPositive().isEqualTo(-down);
    assertThat(players.rating(ada.id(), "blitz").rating()).isEqualTo(1500 + up, within(0.5));
  }
  @Test void leDrapeauTombeToutSeul() {
    var id = games.start(ada, bob, null, new Games.Setting(0.25, 0, true), Board.START);
    play(id, "e2e4", "e7e5");
    clock.pass(14_800);
    play(id, "g1f3");
    clock.pass(14_900);
    play(id, "b8c6");
    // Il reste deux dixièmes de seconde aux blancs, à la vraie horloge du planificateur ; personne ne demande rien.
    clock.pass(300);
    until(() -> db.one("SELECT status FROM games WHERE id = ?", r -> r.getString(1), id).equals("black"));
  }
  @Test void auTempsContreUnRoiSeulCEstNul() {
    var id = games.start(ada, bob, null, new Games.Setting(1.0, 0, false), "8/8/8/4k3/8/8/4P3/4K3 w - - 0 1");
    play(id, "e2e4", "e5d4");
    clock.pass(60_000);
    ended(id, "draw", "time");
  }
  @Test void sansPremierCoupLaPartieEstAnnulee() {
    var id = game();
    clock.pass(59_000);
    ended(id, "playing", "null");
    clock.pass(1_000);
    ended(id, "aborted", "aborted");
    assertThat(players.ratings(ada.id()).get("blitz")).isNull();
  }
  @Test void leMatFinitLaPartie() {
    var id = game();
    play(id, "f2f3", "e7e5", "g2g4", "d8h4");
    ended(id, "black", "mate");
    assertThat(read(id).get("legal")).isEqualTo(List.of());
  }
  @Test void onNeJoueNiALaPlaceDeLAutreNiUnCoupInterdit() {
    var id = game();
    assertThatThrownBy(() -> games.move(id, bob.id(), 0, "e7e5")).hasMessage("Ce n'est pas à vous de jouer.");
    assertThatThrownBy(() -> games.move(id, ada.id(), 0, "e2e5")).hasMessage("Ce coup n'est pas permis.");
    assertThatThrownBy(() -> games.move(id, member("Eve").id(), 0, "e2e4")).hasMessage("Vous ne jouez pas cette partie.");
    assertThat(moves(id)).isEmpty();
  }
  @Test void unCoupRenvoyeNeCompteQuUneFois() {
    var id = game();
    games.move(id, ada.id(), 0, "e2e4");
    games.move(id, ada.id(), 0, "e2e4");
    assertThat(moves(id)).hasSize(1);
    assertThatThrownBy(() -> games.move(id, ada.id(), 0, "d2d4")).hasMessage("Ce n'est pas à vous de jouer.");
  }
  @Test void nullitesProposeeRefuseePuisAcceptee() {
    var id = game();
    assertThatThrownBy(() -> games.act(id, ada.id(), "draw")).hasMessage("Jouez d'abord un coup.");
    play(id, "e2e4", "e7e5");
    games.act(id, ada.id(), "draw");
    assertThat(read(id).get("offer")).isEqualTo("white");
    games.act(id, ada.id(), "draw");
    ended(id, "playing", "null");
    games.act(id, bob.id(), "decline");
    assertThat(read(id).get("offer")).isNull();
    games.act(id, ada.id(), "draw");
    play(id, "g1f3");
    assertThat(read(id).get("offer")).as("jouer ne retire pas sa propre offre").isEqualTo("white");
    play(id, "b8c6");
    assertThat(read(id).get("offer")).as("l'autre joue : il refuse").isNull();
    games.act(id, bob.id(), "draw");
    games.act(id, ada.id(), "draw");
    ended(id, "draw", "agreement");
  }
  @Test void tripleRepetitionReclameeQuintupleAutomatique() {
    var dance = new String[] {"g1f3", "g8f6", "f3g1", "f6g8"};
    var id = game();
    play(id, dance);
    assertThat(read(id).get("claimable")).isEqualTo(false);
    play(id, dance);
    assertThat(read(id).get("claimable")).isEqualTo(true);
    games.act(id, ada.id(), "draw");
    ended(id, "draw", "repetition");
    var other = game();
    for (int i = 0; i < 4; i++) play(other, dance);
    ended(other, "draw", "repetition");
  }
  @Test void abandonnerAvantDeCommencerNeCoutePasDePoints() {
    var id = game();
    play(id, "e2e4");
    games.act(id, bob.id(), "resign");
    ended(id, "aborted", "aborted");
    var other = game();
    play(other, "e2e4", "e7e5");
    assertThatThrownBy(() -> games.act(other, ada.id(), "abort")).hasMessageContaining("commencée");
    games.act(other, ada.id(), "resign");
    ended(other, "black", "resign");
  }
  @Test void unArretNeCouteDeTempsAPersonne() {
    var id = game();
    play(id, "e2e4", "e7e5");
    clock.pass(5_000);
    play(id, "g1f3");
    games.act(id, ada.id(), "draw");
    var before = read(id);
    games.close();
    clock.pass(3_600_000);
    start();
    var after = read(id);
    assertThat(after.get("moves")).isEqualTo(before.get("moves"));
    assertThat(after.get("offer")).isEqualTo("white");
    assertThat(left(id, "white")).isEqualTo(177_000);
    assertThat(left(id, "black")).isEqualTo(180_000);
    play(id, "b8c6");
    ended(id, "playing", "null");
  }
  @Test void unAdversairePartiPeutPerdre() {
    var a = hub.join(ada.id(), m -> {});
    var b = hub.join(bob.id(), m -> {});
    var id = game();
    play(id, "e2e4", "e7e5");
    hub.leave(b);
    clock.pass(44_000);
    assertThatThrownBy(() -> games.act(id, ada.id(), "claim")).hasMessage("Votre adversaire est encore là.");
    clock.pass(1_000);
    hub.join(bob.id(), m -> {});
    assertThatThrownBy(() -> games.act(id, ada.id(), "claim")).hasMessage("Votre adversaire est encore là.");
    hub.leave(a);
    clock.pass(46_000);
    games.act(id, bob.id(), "claim");
    ended(id, "black", "away");
  }
  @Test void laRevancheInverseLesCouleurs() {
    var id = game();
    play(id, "f2f3", "e7e5", "g2g4", "d8h4");
    games.act(id, ada.id(), "rematch");
    assertThat(read(id).get("rematch")).isNull();
    games.act(id, bob.id(), "rematch");
    games.act(id, bob.id(), "rematch");
    var next = read((String) read(id).get("rematch"));
    assertThat(((Map<?, ?>) next.get("white")).get("id")).isEqualTo(bob.id());
    assertThat(next.get("rated")).isEqualTo(true);
  }
  @Test void lOrdinateurRepondEtLonReprend() {
    var id = games.start(null, ada, 1, new Games.Setting(null, null, false), Board.START);
    until(() -> moves(id).size() == 1);
    var legal = (List<?>) read(id).get("legal");
    games.move(id, ada.id(), 1, (String) legal.getFirst());
    until(() -> moves(id).size() == 3);
    games.act(id, ada.id(), "takeback");
    assertThat(moves(id)).hasSize(1);
    assertThat(turn(id)).isEqualTo("black");
    games.act(id, ada.id(), "resign");
    ended(id, "aborted", "aborted");
  }
  @Test void centPartiesDeFrontSansCroisement() throws Exception {
    var ids = new ArrayList<String>();
    var pairs = new ArrayList<Player[]>();
    for (int i = 0; i < 100; i++) { var p = new Player[] {players.pass("ici" + i), players.pass("ici" + i)}; pairs.add(p); ids.add(games.start(p[0], p[1], null, new Games.Setting(5.0, 0, false), Board.START)); }
    var scholar = new String[] {"e2e4", "e7e5", "d1h5", "b8c6", "f1c4", "g8f6", "h5f7"};
    try (var pool = Executors.newFixedThreadPool(24)) {
      var done = new ArrayList<java.util.concurrent.Future<?>>();
      // Chaque coup part deux fois, de deux fils : un seul doit compter.
      for (int twice = 0; twice < 2; twice++) for (int i = 0; i < 100; i++) { int n = i; done.add(pool.submit(() -> { for (int k = 0; k < scholar.length; k++) { int ply = k; until(() -> moves(ids.get(n)).size() >= ply); try { games.move(ids.get(n), pairs.get(n)[k % 2].id(), k, scholar[k]); } catch (fr.roque.play.Problem e) { assertThat(moves(ids.get(n)).size()).isGreaterThan(k); } } })); }
      for (var d : done) d.get();
    }
    for (var id : ids) { ended(id, "white", "mate"); assertThat(moves(id)).hasSize(7); }
  }
  @Test void deuxFinsSimultaneesNePerdentAucunPoint() throws Exception {
    var ids = new ArrayList<String>();
    for (int i = 0; i < 20; i++) { var id = i % 2 == 0 ? games.start(ada, bob, null, BLITZ, Board.START) : games.start(bob, ada, null, BLITZ, Board.START); games.move(id, (i % 2 == 0 ? ada : bob).id(), 0, "e2e4"); games.move(id, (i % 2 == 0 ? bob : ada).id(), 1, "e7e5"); ids.add(id); }
    try (var pool = Executors.newFixedThreadPool(10)) { var all = ids.stream().map(id -> pool.submit(() -> games.act(id, ada.id(), "resign"))).toList(); for (var f : all) f.get(); }
    assertThat(((Map<?, ?>) players.ratings(ada.id()).get("blitz")).get("games")).isEqualTo(20);
    assertThat(players.rating(ada.id(), "blitz").rating()).isLessThan(1200);
  }

  @Test void leSalonApparieLesPlusProches() {
    var heard = new CopyOnWriteArrayList<String>();
    for (var p : List.of(ada, bob)) hub.join(p.id(), heard::add);
    assertThatThrownBy(() -> lobby.seek(member("Hors ligne"), BLITZ, "any")).hasMessageContaining("reliée");
    assertThat(lobby.seek(ada, BLITZ, "white")).isNull();
    assertThat(lobby.seek(bob, new Games.Setting(5.0, 0, true), "any")).as("autre cadence").isNull();
    assertThat(lobby.seek(bob, BLITZ, "white")).as("tous deux veulent les blancs").isNull();
    var id = lobby.seek(bob, BLITZ, "any");
    assertThat(((Map<?, ?>) read(id).get("white")).get("id")).isEqualTo(ada.id());
    assertThat(lobby.seeks()).isEmpty();
    assertThat(heard).filteredOn(m -> m.contains("\"start\"")).hasSize(2);
    assertThatThrownBy(() -> lobby.seek(ada, BLITZ, "any")).hasMessageContaining("partie en cours");
  }
  @Test void unDefiNeSertQuUneFois() {
    var id = lobby.challenge(ada, BLITZ, "black");
    assertThatThrownBy(() -> lobby.accept(id, ada)).hasMessageContaining("propre défi");
    assertThatThrownBy(() -> lobby.accept(id, players.pass("x"))).hasMessageContaining("compte");
    var game = lobby.accept(id, bob);
    assertThat(((Map<?, ?>) read(game).get("black")).get("id")).isEqualTo(ada.id());
    assertThatThrownBy(() -> lobby.accept(id, member("Tard"))).hasMessageContaining("déjà été relevé");
  }
  @Test void unPassantQuiSInscritGardeSesParties() {
    var guest = players.pass("train");
    var id = games.start(guest, ada, null, new Games.Setting(5.0, 0, true), Board.START);
    assertThat(read(id).get("rated")).as("jamais classée").isEqualTo(false);
    games.move(id, guest.id(), 0, "e2e4");
    games.move(id, ada.id(), 1, "e7e5");
    games.act(id, ada.id(), "resign");
    var name = "Zoé " + ++count;
    var known = players.join(name, "motdepasse", guest, "train");
    assertThat(known.id()).isEqualTo(guest.id());
    games.close(); start();
    assertThat(games.pgn(id)).contains("[White \"" + name + "\"]");
  }

  @Test void leFormatDEchangeFaitLAllerRetour() {
    var id = game();
    clock.pass(3000);
    play(id, "e2e4", "e7e5");
    clock.pass(63_000);
    play(id, "g1f3");
    games.act(id, bob.id(), "resign");
    var text = games.pgn(id);
    assertThat(text).contains("[Opening \"", "[TimeControl \"180+2\"]", "2. Nf3 { [%clk 0:01:59] }", "[Result \"1-0\"]");
    var again = games.bring(ada, text, "white");
    assertThat(read(again).get("moves").toString()).contains("Nf3");
    assertThat(read(again).get("status")).isEqualTo("white");
    assertThat(Pgn.read(games.pgn(again)).moves()).isEqualTo(Pgn.read(text).moves());
    assertThatThrownBy(() -> games.move(again, ada.id(), 3, "b8c6")).hasMessage("Vous ne jouez pas cette partie.");
    var bare = games.bring(ada, "[White \"Zed\"]\n[Black \"Abe\"]\n\n1. e4 e5 1-0", null);
    assertThat(games.pgn(bare)).containsSubsequence("[White \"Zed\"]", "[Black \"Abe\"]", "[Result \"1-0\"]", "1. e4 e5 1-0");
    assertThatThrownBy(() -> games.bring(ada, "1. e4 e5 2. Ke3", null)).hasMessageContaining("Ke3");
    assertThatThrownBy(() -> games.bring(ada, "bonjour", null)).isInstanceOf(fr.roque.play.Problem.class);
  }

  @Test void lAnalyseTrouveLaGaffeEtEnFaitUnExercice() {
    var id = game();
    // Les noirs laissent le mat du berger.
    play(id, "e2e4", "e7e5", "d1h5", "b8c6", "f1c4", "g8f6", "h5f7");
    try (var analyst = new Analyst(db, clock, hub, games, ENGINES, JSON)) {
      analyst.ask(id);
      until(() -> read(id).get("analysis") != null);
      var a = (com.fasterxml.jackson.databind.JsonNode) read(id).get("analysis");
      assertThat(a.path("evals")).hasSize(8);
      assertThat(a.path("evals").path(5).path("judgment").asText()).isEqualTo("blunder");
      assertThat(a.path("black").path("blunders").asInt()).isEqualTo(1);
      assertThat(a.path("evals").path(6).path("mate").asInt()).isEqualTo(1);
      assertThat(a.path("evals").path(6).path("line").path(0).asText()).isEqualTo("Qxf7#");

      var next = analyst.next(bob.id());
      var e = (Map<?, ?>) next.get("exercise");
      assertThat(e.get("played")).isEqualTo("Nf6");
      long x = (long) e.get("id");
      assertThatThrownBy(() -> analyst.answer(ada.id(), x, "g7g6")).hasMessageContaining("n'existe plus");
      assertThat(analyst.answer(bob.id(), x, "g8f6").get("right")).isEqualTo(false);
      assertThat(analyst.next(bob.id()).get("exercise")).isNull();
      clock.pass(600_000);
      assertThat(analyst.answer(bob.id(), x, (String) analyst.answer(bob.id(), x, null).get("best"))).containsEntry("right", true).containsEntry("days", 1);
      clock.pass(Duration.ofDays(1).toMillis());
      assertThat(analyst.answer(bob.id(), x, "g7g6")).as("un autre bon coup est accepté").containsEntry("right", true).containsEntry("days", 3);
      assertThat(analyst.position(Board.START).get("played").toString()).contains("e2e4");
      assertThat(analyst.next(ada.id()).get("total")).isEqualTo(0);
    }
  }

  @Test void glickoSuitLExempleDeSonAuteur() {
    // http://www.glicko.net/glicko/glicko2.pdf
    var g = new Glicko(1500, 200, 0.06).play(new Glicko.Result(new Glicko(1400, 30, 0.06), 1), new Glicko.Result(new Glicko(1550, 100, 0.06), 0), new Glicko.Result(new Glicko(1700, 300, 0.06), 0));
    assertThat(g.rating()).isEqualTo(1464.06, within(0.02));
    assertThat(g.deviation()).isEqualTo(151.52, within(0.02));
    assertThat(g.volatility()).isEqualTo(0.05999, within(0.00001));
    assertThat(new Glicko(1500, 60, 0.06).after(365).deviation()).isBetween(330.0, 350.0);
  }
  @Test void lesOuverturesPortentLeurNomFrancais() {
    assertThat(Openings.size()).isGreaterThan(3500);
    var b = new Board();
    for (var m : List.of("e2e4", "c7c5")) b.make(b.move(m));
    assertThat(Openings.of(b).name()).isEqualTo("Défense sicilienne");
    b = new Board();
    for (var m : List.of("e2e4", "e7e6")) b.make(b.move(m));
    assertThat(Openings.of(b).name()).isEqualTo("Défense française");
  }
  @Test void unMotDePasseFauxNOuvreRien() {
    assertThat(players.check(ada.name().toUpperCase(), "motdepasse", "a").id()).isEqualTo(ada.id());
    for (int i = 0; i < 10; i++) assertThatThrownBy(() -> players.check(ada.name(), "mauvais", "b")).hasMessage("Nom ou mot de passe incorrect.");
    assertThatThrownBy(() -> players.check(ada.name(), "motdepasse", "b")).hasMessageContaining("Trop d'essais");
    var token = players.open(ada);
    assertThat(players.who(token)).isEqualTo(ada);
    clock.pass(Duration.ofDays(91).toMillis());
    assertThat(players.who(token)).isNull();
    assertThatThrownBy(() -> players.join(ada.name().toLowerCase(), "motdepasse", null, "c")).hasMessage("Ce nom est déjà pris.");
  }
}
