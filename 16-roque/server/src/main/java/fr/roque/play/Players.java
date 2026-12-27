package fr.roque.play;

import fr.roque.Db;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/** Les membres du club, les gens de passage, et leurs classements. */
public final class Players {
  public record Player(long id, String name, boolean guest, String letters) {}
  public static final List<String> PACES = List.of("bullet", "blitz", "rapide");
  private static final int ROUNDS = 300_000;
  private static final SecureRandom RANDOM = new SecureRandom();
  private static final Pattern NAME = Pattern.compile("[\\p{L}\\p{N}](?:[\\p{L}\\p{N}_ -]{0,18}[\\p{L}\\p{N}])");
  private static final Db.Read<Player> READ = r -> new Player(r.getLong("id"), r.getString("name"), r.getString("password") == null, r.getString("letters"));

  private final Db db;
  private final Clock clock;
  private final Throttle attempts, arrivals;
  private final String decoy = hash("personne");
  public Players(Db db, Clock clock) { this.db = db; this.clock = clock; attempts = new Throttle(10, 300_000, clock); arrivals = new Throttle(30, 3_600_000, clock); }

  private static String checkName(String name) {
    var n = name == null ? "" : name.strip().replaceAll("\\s+", " ");
    if (!NAME.matcher(n).matches()) throw Problem.bad("Un nom a de 2 à 20 lettres ou chiffres.");
    if (n.toLowerCase().matches("(ordinateur|passant).*")) throw Problem.bad("Ce nom est réservé.");
    return n;
  }
  /** Crée un compte. guest : la personne de passage qui s'inscrit garde ses parties. */
  public Player join(String name, String password, Player guest, String ip) {
    var n = checkName(name);
    if (password == null || password.length() < 8 || password.length() > 200) throw Problem.bad("Le mot de passe a au moins 8 caractères.");
    arrive(ip);
    var hash = hash(password);
    try {
      return db.tx(t -> {
        if (guest == null || !guest.guest) return t.one("INSERT INTO players (name, password) VALUES (?, ?) RETURNING *", READ, n, hash);
        t.run("UPDATE games SET white_name = CASE WHEN white = ? THEN ? ELSE white_name END, black_name = CASE WHEN black = ? THEN ? ELSE black_name END WHERE white = ? OR black = ?", guest.id, n, guest.id, n, guest.id, guest.id);
        return t.one("UPDATE players SET name = ?, password = ? WHERE id = ? RETURNING *", READ, n, hash, guest.id);
      });
    } catch (Db.Failure e) {
      if (e.getCause() instanceof SQLException s && "23505".equals(s.getSQLState())) throw new Problem(409, "TAKEN", "Ce nom est déjà pris.");
      throw e;
    }
  }
  public Player pass(String ip) {
    arrive(ip);
    return db.one("INSERT INTO players (name) VALUES (?) RETURNING *", READ, "Passant " + (100_000 + RANDOM.nextInt(900_000)) + "." + RANDOM.nextInt(100));
  }
  private void arrive(String ip) { if (arrivals.blocked(ip)) throw new Problem(429, "SLOW", "Trop d'inscriptions depuis cette adresse. Réessayez dans une heure."); arrivals.failed(ip); }
  public Player check(String name, String password, String ip) {
    if (attempts.blocked(ip)) throw new Problem(429, "SLOW", "Trop d'essais. Réessayez dans quelques minutes.");
    var found = db.one("SELECT *, password AS secret FROM players WHERE lower(name) = lower(?) AND password IS NOT NULL", r -> Map.entry(READ.row(r), r.getString("secret")), name == null ? "" : name.strip());
    boolean ok = verify(password == null ? "" : password, found == null ? decoy : found.getValue());
    if (found == null || !ok) { attempts.failed(ip); throw new Problem(401, "WRONG", "Nom ou mot de passe incorrect."); }
    return found.getKey();
  }

  // Sessions

  public String open(Player p) {
    var b = new byte[32];
    RANDOM.nextBytes(b);
    var token = Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    db.run("INSERT INTO sessions VALUES (?, ?, ?)", fingerprint(token), p.id, clock.instant().plus(Duration.ofDays(90)));
    return token;
  }
  public Player who(String token) { return token == null ? null : db.one("SELECT p.* FROM sessions s JOIN players p ON p.id = s.player WHERE s.token = ? AND s.expires > ?", READ, fingerprint(token), clock.instant()); }
  public void close(String token) { if (token != null) db.run("DELETE FROM sessions WHERE token = ?", fingerprint(token)); }
  public void tidy() {
    db.run("DELETE FROM sessions WHERE expires < ?", clock.instant());
    db.run("DELETE FROM players p WHERE password IS NULL AND created < ? AND NOT EXISTS (SELECT 1 FROM sessions WHERE player = p.id) AND NOT EXISTS (SELECT 1 FROM games WHERE status = 'playing' AND (white = p.id OR black = p.id))", clock.instant().minus(Duration.ofDays(1)));
    db.run("DELETE FROM challenges WHERE created < ?", clock.instant().minus(Duration.ofDays(7)));
  }
  public void letters(Player p, String letters) { if (!letters.matches("fr|en")) throw Problem.bad("Notation inconnue."); db.run("UPDATE players SET letters = ? WHERE id = ?", letters, p.id); }
  public Player get(long id) { return db.one("SELECT * FROM players WHERE id = ?", READ, id); }
  public Player named(String name) { return db.one("SELECT * FROM players WHERE lower(name) = lower(?)", READ, name); }

  // Classements

  public Glicko rating(Db.Tx t, long player, String pace) throws SQLException {
    var g = t.one("SELECT * FROM ratings WHERE player = ? AND pace = ?", r -> new Glicko(r.getDouble("rating"), r.getDouble("deviation"), r.getDouble("volatility")).after(Duration.between(Db.instant(r, "last"), clock.instant()).toSeconds() / 86_400.0), player, pace);
    return g == null ? Glicko.NEW : g;
  }
  public Glicko rating(long player, String pace) { return db.tx(t -> rating(t, player, pace)); }
  void save(Db.Tx t, long player, String pace, Glicko g) throws SQLException {
    t.run("INSERT INTO ratings VALUES (?, ?, ?, ?, ?, 1, ?) ON CONFLICT (player, pace) DO UPDATE SET rating = excluded.rating, deviation = excluded.deviation, volatility = excluded.volatility, games = ratings.games + 1, last = excluded.last", player, pace, g.rating(), g.deviation(), g.volatility(), clock.instant());
  }
  public Map<String, Object> ratings(long player) {
    var out = new LinkedHashMap<String, Object>();
    for (var p : PACES) out.put(p, null);
    for (var e : db.list("SELECT * FROM ratings WHERE player = ?", r -> Map.entry(r.getString("pace"), Map.of("rating", Math.round(r.getDouble("rating")), "games", r.getInt("games"), "uncertain", r.getDouble("deviation") > 110)), player)) out.put(e.getKey(), e.getValue());
    return out;
  }

  private static byte[] fingerprint(String token) { try { return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)); } catch (GeneralSecurityException e) { throw new IllegalStateException(e); } }
  private static String hash(String password) { var salt = new byte[16]; RANDOM.nextBytes(salt); return Base64.getEncoder().encodeToString(salt) + ":" + Base64.getEncoder().encodeToString(derive(password, salt)); }
  private static boolean verify(String password, String kept) { var p = kept.split(":"); return MessageDigest.isEqual(derive(password, Base64.getDecoder().decode(p[0])), Base64.getDecoder().decode(p[1])); }
  private static byte[] derive(String password, byte[] salt) { try { return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(new PBEKeySpec(password.toCharArray(), salt, ROUNDS, 256)).getEncoded(); } catch (GeneralSecurityException e) { throw new IllegalStateException(e); } }
  static String newId() { var a = "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"; var s = new StringBuilder(); for (int i = 0; i < 8; i++) s.append(a.charAt(RANDOM.nextInt(a.length()))); return s.toString(); }
}
