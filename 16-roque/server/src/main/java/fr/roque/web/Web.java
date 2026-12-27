package fr.roque.web;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import fr.roque.App;
import fr.roque.Db;
import fr.roque.chess.Board;
import fr.roque.play.Analyst;
import fr.roque.play.Games;
import fr.roque.play.Hub;
import fr.roque.play.Lobby;
import fr.roque.play.Players;
import fr.roque.play.Players.Player;
import fr.roque.play.Problem;
import io.jooby.Context;
import io.jooby.Jooby;
import io.jooby.Server;
import io.jooby.ServerOptions;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import org.slf4j.LoggerFactory;

/** L'adresse /api, le canal en direct, et l'interface. */
public final class Web implements AutoCloseable {
  private interface Answer { Object to(Context c) throws IOException; }
  private static final String CSP = "default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; font-src 'self'; img-src 'self' data:; connect-src 'self'; form-action 'none'; base-uri 'none'; frame-ancestors 'none'";
  private static final Map<String, String> TYPES = Map.of("html", "text/html;charset=utf-8", "js", "text/javascript;charset=utf-8", "css", "text/css;charset=utf-8", "svg", "image/svg+xml", "woff2", "font/woff2");
  private static final Object NOTHING = Map.of();

  private final App.Settings settings;
  private final Db db;
  private final ObjectMapper json;
  private final Hub hub;
  private final Players players;
  private final Games games;
  private final Lobby lobby;
  private final Analyst analyst;
  private final Jooby app = new Jooby();
  private final Server server;

  public Web(App.Settings settings, Db db, ObjectMapper json, Hub hub, Players players, Games games, Lobby lobby, Analyst analyst) {
    this.settings = settings; this.db = db; this.json = json; this.hub = hub; this.players = players; this.games = games; this.lobby = lobby; this.analyst = analyst;
    app.setTmpdir(Path.of(System.getProperty("java.io.tmpdir"))); // sinon Jooby crée un dossier là où on l'a lancé
    app.setWorker(Executors.newFixedThreadPool(48, Thread.ofPlatform().daemon().name("web-", 0).factory()));
    app.error((c, e, code) -> {
      // Jooby enveloppe parfois l'erreur d'origine.
      var cause = e;
      while (cause.getCause() != null && !(cause instanceof Problem)) cause = cause.getCause();
      if (cause instanceof Problem p) reply(c, p.status, Map.of("code", p.code, "message", p.getMessage()));
      else if (code.value() < 500) reply(c, code.value(), Map.of("code", code.value() == 404 ? "MISSING" : "INVALID", "message", code.value() == 404 ? "Cette adresse n'existe pas." : code.value() == 413 ? "C'est trop gros." : "Demande illisible."));
      else { LoggerFactory.getLogger(Web.class).error("{} {}", c.getMethod(), c.getRequestPath(), e); reply(c, 500, Map.of("code", "ERROR", "message", "Le serveur a rencontré un problème.")); }
    });
    people();
    play();
    study();
    app.ws("/api/live", (c, w) -> {
      // Une autre page web ne doit pas pouvoir se brancher ici avec les cookies de la personne.
      var origin = c.header("Origin").valueOrNull();
      boolean foreign = origin != null && !URI.create(origin).getAuthority().equals(c.header("Host").value(""));
      var me = foreign ? null : who(c);
      var client = new AtomicReference<Hub.Client>();
      w.onConnect(ws -> { if (foreign) ws.close(); else { client.set(hub.join(me == null ? null : me.id(), text -> { if (ws.isOpen()) ws.send(text); })); hub.tell(client.get(), "hello", Map.of()); } });
      w.onMessage((ws, m) -> {
        var k = client.get();
        if (k == null) return;
        JsonNode n;
        try { n = json.readTree(m.value()); } catch (JsonProcessingException e) { return; }
        var topic = n.path("topic").asText("");
        switch (n.path("do").asText("")) {
          case "watch" -> { if (topic.matches("lobby|game:\\w{1,12}")) { hub.watch(k, topic); hub.tell(k, "watching", Map.of("topic", topic)); } }
          case "unwatch" -> hub.unwatch(k, topic);
          case "ping" -> hub.tell(k, "pong", Map.of());
          default -> { }
        }
      });
      w.onClose((ws, s) -> gone(client, me));
      w.onError((ws, e) -> gone(client, me));
    });
    app.get("/*", this::file);
    server = Server.loadServer(new ServerOptions().setPort(settings.port()).setHost("0.0.0.0").setMaxRequestSize(1 << 20).setCompressionLevel(4).setDefaultHeaders(false));
    server.start(app);
  }
  private void gone(AtomicReference<Hub.Client> client, Player me) {
    var k = client.getAndSet(null);
    if (k == null) return;
    hub.leave(k);
    if (me != null && !hub.online(me.id())) lobby.withdraw(me.id());
  }
  @Override public void close() { server.stop(); }

  // Le socle

  private void route(String method, String path, Answer a) {
    app.route(method, "/api/" + path, c -> {
      if (!method.equals("GET") && !c.header("Content-Type").value("").startsWith("application/json")) throw new Problem(415, "TYPE", "Type de contenu inattendu.");
      try { return reply(c, 200, a.to(c)); } catch (JsonProcessingException e) { throw Problem.bad("Demande illisible."); }
    });
  }
  private Context reply(Context c, int status, Object body) {
    try { return c.setResponseCode(status).setResponseHeader("Cache-Control", "no-store").setResponseHeader("X-Content-Type-Options", "nosniff").setResponseType("application/json;charset=utf-8").send(json.writeValueAsBytes(body)); } catch (JsonProcessingException e) { throw new IllegalStateException(e); }
  }
  private Player who(Context c) { return players.who(c.cookie("roque").valueOrNull()); }
  /** Quelqu'un, inscrit ou de passage. */
  private Player anyone(Context c) { var p = who(c); if (p == null) throw new Problem(401, "SIGNED_OUT", "Connectez-vous d'abord."); return p; }
  private Player member(Context c) { var p = anyone(c); if (p.guest()) throw new Problem(403, "GUEST", "Il faut un compte pour cela."); return p; }
  private JsonNode body(Context c) throws IOException { var b = c.body().value(""); return json.readTree(b.isBlank() ? "{}" : b); }
  private String ip(Context c) { var f = c.header("X-Forwarded-For").valueOrNull(); if (settings.trustProxy() && f != null) { var p = f.split(","); return p[p.length - 1].strip(); } return c.getRemoteAddress(); }
  private Object signIn(Context c, Player p) {
    var secure = settings.trustProxy() && "https".equals(c.header("X-Forwarded-Proto").value("")) ? "; Secure" : "";
    c.setResponseHeader("Set-Cookie", "roque=" + players.open(p) + "; Path=/; Max-Age=7776000; HttpOnly; SameSite=Lax" + secure);
    return Map.of("player", p);
  }
  private static Games.Setting setting(JsonNode b) { return new Games.Setting(b.path("minutes").isNumber() ? b.path("minutes").asDouble() : null, b.path("increment").isNumber() ? b.path("increment").asInt() : null, b.path("rated").asBoolean()); }

  private Object file(Context c) throws IOException {
    var path = c.getRequestPath();
    if (path.startsWith("/api/")) throw Problem.missing("Cette adresse n'existe pas.");
    var name = path.matches("/[\\w./-]+\\.\\w+") && !path.contains("..") ? path : "/index.html";
    var bytes = read(name);
    if (bytes == null) { if (path.startsWith("/assets/")) throw Problem.missing("Cette adresse n'existe pas."); name = "/index.html"; bytes = read(name); }
    if (bytes == null) throw Problem.missing("L'interface n'a pas été construite.");
    return c.setResponseHeader("Content-Security-Policy", CSP).setResponseHeader("X-Content-Type-Options", "nosniff").setResponseHeader("Referrer-Policy", "same-origin").setResponseHeader("Cache-Control", name.startsWith("/assets/") ? "public, max-age=31536000, immutable" : "no-cache")
        .setResponseType(TYPES.getOrDefault(name.substring(name.lastIndexOf('.') + 1), "application/octet-stream")).send(bytes);
  }
  private static byte[] read(String name) throws IOException { try (var in = Web.class.getResourceAsStream("/public" + name)) { return in == null ? null : in.readAllBytes(); } }

  // Les gens

  private void people() {
    route("GET", "health", c -> db.one("SELECT 1", r -> Map.of("ok", true)));
    route("GET", "session", c -> { var m = new LinkedHashMap<String, Object>(); var p = who(c); m.put("player", p); m.put("ratings", p == null ? null : players.ratings(p.id())); return m; });
    route("POST", "session", c -> { var b = body(c); return signIn(c, players.check(b.path("name").asText(), b.path("password").asText(), ip(c))); });
    route("DELETE", "session", c -> { players.close(c.cookie("roque").valueOrNull()); c.setResponseHeader("Set-Cookie", "roque=; Path=/; Max-Age=0; HttpOnly; SameSite=Lax"); return NOTHING; });
    route("POST", "guest", c -> { var p = who(c); return p != null ? Map.of("player", p) : signIn(c, players.pass(ip(c))); });
    route("POST", "players", c -> { var b = body(c); return signIn(c, players.join(b.path("name").asText(), b.path("password").asText(), who(c), ip(c))); });
    route("PUT", "letters", c -> { players.letters(anyone(c), body(c).path("letters").asText()); return NOTHING; });
    route("GET", "leaders", c -> {
      var m = new LinkedHashMap<String, Object>();
      for (var pace : Players.PACES) m.put(pace, db.list("SELECT p.name, r.rating, r.games, r.deviation FROM ratings r JOIN players p ON p.id = r.player WHERE r.pace = ? AND r.games >= 5 AND p.password IS NOT NULL ORDER BY r.rating DESC LIMIT 20", r -> Map.of("name", r.getString("name"), "rating", Math.round(r.getDouble("rating")), "games", r.getInt("games"), "uncertain", r.getDouble("deviation") > 110), pace));
      return m;
    });
    route("GET", "players/{name}", c -> {
      var p = named(c);
      var m = new LinkedHashMap<String, Object>();
      m.put("id", p.id()); m.put("name", p.name()); m.put("guest", p.guest()); m.put("online", hub.online(p.id())); m.put("ratings", players.ratings(p.id()));
      m.put("since", db.one("SELECT created FROM players WHERE id = ?", r -> Db.instant(r, "created").toEpochMilli(), p.id()));
      m.put("record", db.one("SELECT count(*) FILTER (WHERE status = CASE WHEN white = ? THEN 'white' ELSE 'black' END) AS won, count(*) FILTER (WHERE status = 'draw') AS drawn, count(*) FILTER (WHERE status = CASE WHEN white = ? THEN 'black' ELSE 'white' END) AS lost FROM games WHERE (white = ? OR black = ?) AND owner IS NULL AND level IS NULL", r -> Map.of("won", r.getInt("won"), "drawn", r.getInt("drawn"), "lost", r.getInt("lost")), p.id(), p.id(), p.id(), p.id()));
      m.put("history", db.list("SELECT pace, ended, CASE WHEN white = ? THEN white_rating + white_gain ELSE black_rating + black_gain END AS rating FROM games WHERE (white = ? OR black = ?) AND rated AND white_gain IS NOT NULL ORDER BY ended DESC LIMIT 1000", r -> Map.of("pace", r.getString("pace"), "at", Db.instant(r, "ended").toEpochMilli(), "rating", r.getInt("rating")), p.id(), p.id(), p.id()).reversed());
      return m;
    });
    route("GET", "players/{name}/games", c -> {
      var p = named(c);
      var me = who(c);
      long before = c.query("before").isMissing() ? Long.MAX_VALUE / 2_000 : c.query("before").longValue(0);
      // Les parties importées ne sont montrées qu'à qui les a apportées.
      var list = db.list("SELECT * FROM games WHERE (white = ? OR black = ? OR owner = ?) AND (owner IS NULL OR owner = ?) AND status NOT IN ('playing', 'aborted') AND created < ? ORDER BY created DESC, id LIMIT 21", r -> {
        var m = new LinkedHashMap<String, Object>();
        m.put("id", r.getString("id")); m.put("white", r.getString("white_name")); m.put("black", r.getString("black_name")); m.put("whiteRating", r.getObject("white_rating")); m.put("blackRating", r.getObject("black_rating"));
        m.put("side", p.id() == r.getLong("white") ? "white" : p.id() == r.getLong("black") ? "black" : null); m.put("gain", p.id() == r.getLong("white") ? r.getObject("white_gain") : r.getObject("black_gain"));
        m.put("status", r.getString("status")); m.put("reason", r.getString("reason")); m.put("plies", r.getInt("plies")); m.put("minutes", r.getBigDecimal("minutes")); m.put("increment", r.getObject("increment")); m.put("pace", r.getString("pace")); m.put("rated", r.getBoolean("rated")); m.put("level", r.getObject("level"));
        m.put("opening", r.getString("opening")); m.put("imported", r.getObject("owner") != null); m.put("analysed", r.getString("analysis") != null); m.put("at", Db.instant(r, "created").toEpochMilli());
        return m;
      }, p.id(), p.id(), p.id(), me == null ? -1 : me.id(), Instant.ofEpochMilli(before));
      boolean more = list.size() > 20;
      var shown = more ? list.subList(0, 20) : list;
      var m = new LinkedHashMap<String, Object>();
      m.put("games", shown); m.put("next", more ? shown.getLast().get("at") : null);
      return m;
    });
    app.get("/api/players/{name}/pgn", c -> {
      var p = named(c);
      var ids = db.list("SELECT id FROM games WHERE (white = ? OR black = ?) AND owner IS NULL AND status NOT IN ('playing', 'aborted') ORDER BY created DESC LIMIT 2000", r -> r.getString(1), p.id(), p.id());
      return pgn(c, "parties-" + p.id(), ids.stream().map(games::pgn).collect(Collectors.joining("\n")));
    });
  }
  private Player named(Context c) { var p = players.named(c.path("name").value()); if (p == null) throw Problem.missing("Personne ne porte ce nom ici."); return p; }
  private static Context pgn(Context c, String name, String text) { return c.setResponseType("application/x-chess-pgn;charset=utf-8").setResponseHeader("X-Content-Type-Options", "nosniff").setResponseHeader("Content-Disposition", "attachment; filename=\"" + name + ".pgn\"").send(text); }

  // Jouer

  private void play() {
    route("GET", "lobby", c -> {
      var p = who(c);
      var m = new LinkedHashMap<String, Object>();
      m.put("seeks", lobby.seeks()); m.put("watch", games.watchable()); m.put("mine", p == null ? List.of() : games.playing(p.id())); m.put("online", hub.count());
      return m;
    });
    route("POST", "seeks", c -> { var m = new LinkedHashMap<String, Object>(); var b = body(c); m.put("game", lobby.seek(anyone(c), setting(b), b.path("color").asText("any"))); return m; });
    route("DELETE", "seeks", c -> { lobby.withdraw(anyone(c).id()); return NOTHING; });
    route("POST", "seeks/{id}/join", c -> Map.of("game", lobby.join(anyone(c), c.path("id").longValue())));
    route("POST", "challenges", c -> { var b = body(c); return Map.of("id", lobby.challenge(anyone(c), setting(b), b.path("color").asText("any"))); });
    route("GET", "challenges/{id}", c -> lobby.challenge(c.path("id").value()));
    route("POST", "challenges/{id}/accept", c -> Map.of("game", lobby.accept(c.path("id").value(), anyone(c))));
    route("DELETE", "challenges/{id}", c -> { lobby.cancel(c.path("id").value(), anyone(c)); return NOTHING; });
    route("POST", "computer", c -> {
      var b = body(c);
      int level = b.path("level").asInt();
      if (level < 1 || level > 8) throw Problem.bad("Un niveau de 1 à 8.");
      var p = anyone(c);
      var color = b.path("color").asText("any");
      boolean white = color.equals("white") || !color.equals("black") && Math.random() < 0.5;
      var s = setting(b);
      var fen = b.path("fen").asText("").isBlank() ? Board.START : b.path("fen").asText();
      return Map.of("game", games.start(white ? p : null, white ? null : p, level, new Games.Setting(s.minutes(), s.increment(), false), fen));
    });
    route("GET", "games/{id}", c -> games.read(c.path("id").value()));
    route("POST", "games/{id}/moves", c -> { var b = body(c); games.move(c.path("id").value(), anyone(c).id(), b.path("ply").asInt(-1), b.path("uci").asText()); return NOTHING; });
    route("POST", "games/{id}/analysis", c -> { member(c); analyst.ask(c.path("id").value()); return NOTHING; });
    route("POST", "games/{id}/{action:resign|abort|draw|decline|takeback|claim|rematch}", c -> { games.act(c.path("id").value(), anyone(c).id(), c.path("action").value()); return NOTHING; });
    route("POST", "games", c -> { var b = body(c); return Map.of("game", games.bring(member(c), b.path("pgn").asText(), b.path("side").asText())); });
    route("DELETE", "games/{id}", c -> { if (db.run("DELETE FROM games WHERE id = ? AND owner = ?", c.path("id").value(), member(c).id()) == 0) throw Problem.missing("On ne supprime que les parties que l'on a apportées."); return NOTHING; });
    app.get("/api/games/{id}/pgn", c -> pgn(c, "roque-" + c.path("id").value(), games.pgn(c.path("id").value())));
  }

  // Étudier

  private void study() {
    route("GET", "position", c -> analyst.position(c.query("fen").value(Board.START)));
    route("POST", "judge", c -> { anyone(c); return analyst.judge(body(c).path("fen").asText()); });
    route("GET", "exercises", c -> analyst.next(member(c).id()));
    route("POST", "exercises/{id}", c -> { var b = body(c); return analyst.answer(member(c).id(), c.path("id").longValue(), b.path("move").isTextual() ? b.path("move").asText() : null); });
  }
}
