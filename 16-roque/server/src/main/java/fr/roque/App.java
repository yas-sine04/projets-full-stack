package fr.roque;

import com.fasterxml.jackson.databind.ObjectMapper;
import fr.roque.engine.Engines;
import fr.roque.play.Analyst;
import fr.roque.play.Games;
import fr.roque.play.Hub;
import fr.roque.play.Lobby;
import fr.roque.play.Players;
import fr.roque.web.Web;
import java.time.Clock;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.LoggerFactory;

/** Assemble le club. */
public final class App implements AutoCloseable {
  public record Settings(int port, String databaseUrl, String databaseUser, String databasePassword, boolean demo, boolean trustProxy) {
    public static Settings from(Map<String, String> env) {
      var url = env.get("DATABASE_URL");
      if (url == null || url.isBlank()) throw new IllegalArgumentException("Il manque la variable DATABASE_URL");
      try { return new Settings(Integer.parseInt(env.getOrDefault("PORT", "8093")), url, env.getOrDefault("DATABASE_USER", "postgres"), env.getOrDefault("DATABASE_PASSWORD", ""), "true".equalsIgnoreCase(env.get("DEMO_DATA")), "true".equalsIgnoreCase(env.get("TRUST_PROXY"))); }
      catch (NumberFormatException e) { throw new IllegalArgumentException("PORT doit être un nombre"); }
    }
  }
  public final Db db;
  public final Players players;
  public final Hub hub;
  public final Games games;
  public final Analyst analyst;
  private final Web web;
  private final ScheduledExecutorService tidy = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("ménage").factory());

  public App(Settings s, Clock clock) {
    db = new Db(s.databaseUrl, s.databaseUser, s.databasePassword);
    var json = new ObjectMapper();
    // Un cœur reste libre pour répondre aux gens pendant que les moteurs réfléchissent.
    var engines = new Engines(Math.max(1, Runtime.getRuntime().availableProcessors() - 1), 18);
    players = new Players(db, clock);
    if (s.demo) Demo.fill(db, clock, engines, json);
    hub = new Hub(json);
    games = new Games(db, clock, hub, players, engines, json);
    analyst = new Analyst(db, clock, hub, games, engines, json);
    web = new Web(s, db, json, hub, players, games, new Lobby(db, clock, hub, players, games), analyst);
    tidy.scheduleWithFixedDelay(() -> { try { players.tidy(); } catch (RuntimeException e) { LoggerFactory.getLogger(App.class).warn("Ménage remis à plus tard : {}", e.getMessage()); } }, 1, 60, TimeUnit.MINUTES);
  }
  @Override public void close() { web.close(); tidy.shutdownNow(); analyst.close(); games.close(); db.close(); }
}
