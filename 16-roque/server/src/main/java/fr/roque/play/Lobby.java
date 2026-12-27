package fr.roque.play;

import fr.roque.Db;
import fr.roque.chess.Board;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/** Trouver quelqu'un avec qui jouer. */
public final class Lobby {
  private record Seek(long id, Players.Player player, Games.Setting setting, String color, long rating, boolean uncertain) {}
  private final List<Seek> seeks = new ArrayList<>();
  private final Db db;
  private final Clock clock;
  private final Hub hub;
  private final Players players;
  private final Games games;
  private long last;
  public Lobby(Db db, Clock clock, Hub hub, Players players, Games games) { this.db = db; this.clock = clock; this.hub = hub; this.players = players; this.games = games; }

  /** Rend le numéro de la partie si quelqu'un attendait déjà, null sinon. */
  public synchronized String seek(Players.Player p, Games.Setting s, String color) {
    color(color);
    if (s.minutes() == null) throw Problem.bad("Choisissez une cadence.");
    if (s.rated() && p.guest()) throw Problem.bad("Il faut un compte pour jouer une partie classée.");
    if (games.busy(p.id())) throw Problem.late("Finissez d'abord votre partie en cours.");
    if (!hub.online(p.id())) throw Problem.bad("La page n'est plus reliée au serveur. Rechargez-la.");
    seeks.removeIf(x -> x.player.id() == p.id());
    var g = players.rating(p.id(), s.pace());
    var mine = new Seek(++last, p, s, color, Math.round(g.rating()), g.uncertain());
    // La force la plus proche d'abord ; jamais plus de 400 points d'écart, sauf si l'un des deux est encore mal connu.
    var best = seeks.stream().filter(x -> x.setting.equals(s) && !(x.color.equals(color) && !color.equals("any")) && hub.online(x.player.id()) && (x.uncertain || mine.uncertain || Math.abs(x.rating - mine.rating) <= 400)).min(java.util.Comparator.comparingLong(x -> Math.abs(x.rating - mine.rating)));
    if (best.isPresent()) return pair(best.get(), p, color);
    seeks.add(mine);
    tell();
    return null;
  }
  public synchronized String join(Players.Player p, long seek) {
    var s = seeks.stream().filter(x -> x.id == seek).findFirst().orElseThrow(() -> Problem.late("Cette demande vient d'être prise ou retirée."));
    if (s.player.id() == p.id()) throw Problem.bad("C'est votre propre demande.");
    if (s.setting.rated() && p.guest()) throw Problem.bad("Il faut un compte pour jouer une partie classée.");
    if (games.busy(p.id())) throw Problem.late("Finissez d'abord votre partie en cours.");
    return pair(s, p, "any");
  }
  private String pair(Seek s, Players.Player other, String color) {
    seeks.removeIf(x -> x.player.id() == s.player.id() || x.player.id() == other.id());
    boolean white = s.color.equals("white") || color.equals("black") || s.color.equals("any") && color.equals("any") && ThreadLocalRandom.current().nextBoolean();
    var id = games.start(white ? s.player : other, white ? other : s.player, null, s.setting, Board.START);
    tell();
    return id;
  }
  public synchronized void withdraw(long player) { if (seeks.removeIf(x -> x.player.id() == player)) tell(); }
  public synchronized List<Map<String, Object>> seeks() {
    var out = new ArrayList<Map<String, Object>>();
    for (var s : seeks) { var m = new LinkedHashMap<String, Object>(); m.put("id", s.id); m.put("player", s.player.name()); m.put("playerId", s.player.id()); m.put("guest", s.player.guest()); m.put("rating", s.player.guest() ? null : s.rating); m.put("minutes", s.setting.minutes()); m.put("increment", s.setting.increment()); m.put("pace", s.setting.pace()); m.put("rated", s.setting.rated()); m.put("color", s.color); out.add(m); }
    return out;
  }
  private void tell() { hub.tell("lobby", "seeks", Map.of("seeks", seeks())); }
  private static void color(String c) { if (c == null || !c.matches("white|black|any")) throw Problem.bad("Couleur inconnue."); }

  // Défis : un lien à envoyer

  public String challenge(Players.Player p, Games.Setting s, String color) {
    color(color);
    if (s.rated() && p.guest()) throw Problem.bad("Il faut un compte pour jouer une partie classée.");
    var id = Players.newId();
    db.run("INSERT INTO challenges (id, player, minutes, increment, rated, color, created) VALUES (?, ?, ?, ?, ?, ?, ?)", id, p.id(), s.minutes(), s.increment(), s.rated(), color, clock.instant());
    return id;
  }
  private record Challenge(long player, Games.Setting setting, String color, String game) {}
  private static final Db.Read<Challenge> READ = r -> new Challenge(r.getLong("player"), new Games.Setting(r.getBigDecimal("minutes") == null ? null : r.getBigDecimal("minutes").doubleValue(), r.getObject("increment", Integer.class), r.getBoolean("rated")), r.getString("color"), r.getString("game"));
  public Map<String, Object> challenge(String id) {
    var c = db.one("SELECT * FROM challenges WHERE id = ?", READ, id);
    if (c == null) throw Problem.missing("Ce défi n'existe plus.");
    var m = new LinkedHashMap<String, Object>();
    m.put("id", id); m.put("player", players.get(c.player).name()); m.put("playerId", c.player); m.put("minutes", c.setting.minutes()); m.put("increment", c.setting.increment()); m.put("rated", c.setting.rated()); m.put("color", c.color); m.put("game", c.game);
    return m;
  }
  public synchronized String accept(String id, Players.Player p) {
    var c = db.one("SELECT * FROM challenges WHERE id = ?", READ, id);
    if (c == null) throw Problem.missing("Ce défi n'existe plus.");
    if (c.game != null) throw Problem.late("Ce défi a déjà été relevé.");
    if (c.player == p.id()) throw Problem.bad("C'est votre propre défi : envoyez le lien à quelqu'un.");
    if (c.setting.rated() && p.guest()) throw Problem.bad("Ce défi compte pour le classement : il faut un compte.");
    var other = players.get(c.player);
    boolean white = c.color.equals("white") || c.color.equals("any") && ThreadLocalRandom.current().nextBoolean();
    var game = games.start(white ? other : p, white ? p : other, null, c.setting, Board.START);
    db.run("UPDATE challenges SET game = ? WHERE id = ?", game, id);
    return game;
  }
  public void cancel(String id, Players.Player p) { db.run("DELETE FROM challenges WHERE id = ? AND player = ? AND game IS NULL", id, p.id()); }
}
