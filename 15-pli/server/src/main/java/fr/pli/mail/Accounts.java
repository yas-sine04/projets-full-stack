package fr.pli.mail;

import fr.pli.Db;
import fr.pli.mime.Address;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.SQLException;
import java.time.Clock;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/** Les domaines, les comptes, leurs adresses et leurs secrets. */
public final class Accounts {
  public record Account(long id, String email, String name, boolean admin) {}
  private static final int ROUNDS = 600_000;
  private static final SecureRandom RANDOM = new SecureRandom();
  private static final Db.Read<Account> ACCOUNT = r -> new Account(r.getLong("id"), r.getString("email"), r.getString("name"), r.getBoolean("admin"));

  private final Db db;
  private final Clock clock;
  public final Throttle attempts;
  /** Comparé quand le compte n'existe pas : la durée de la réponse ne dit pas quels comptes existent. */
  private final String decoy = hash("personne");

  public Accounts(Db db, Clock clock) { this.db = db; this.clock = clock; attempts = new Throttle(10, 300_000, clock); }

  public static String normal(String address) { return address == null ? "" : address.strip().toLowerCase(Locale.ROOT); }

  // Domaines

  public void addDomain(String name) {
    var n = normal(name);
    if (!Address.valid("x@" + n) || !n.contains(".")) throw Problem.bad("Ce nom de domaine ne convient pas.");
    try {
      var g = KeyPairGenerator.getInstance("RSA");
      g.initialize(2048);
      if (db.run("INSERT INTO domains (name, selector, private_key) VALUES (?, 'pli', ?) ON CONFLICT DO NOTHING", n, Base64.getEncoder().encodeToString(g.generateKeyPair().getPrivate().getEncoded())) == 0) throw new Problem(409, "EXISTS", "Ce domaine est déjà là.");
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }
  public boolean local(String domain) { return db.one("SELECT 1 FROM domains WHERE name = ?", r -> true, normal(domain)) != null; }
  static String domain(String address) { return address.substring(address.lastIndexOf('@') + 1).toLowerCase(Locale.ROOT); }

  // Comptes

  public long create(String email, String name, String password, boolean admin) {
    var e = normal(email);
    if (!Address.valid(e) || e.contains("+")) throw Problem.bad("Cette adresse ne convient pas.");
    if (!local(domain(e))) throw Problem.bad("Ajoutez d'abord le domaine " + domain(e) + ".");
    if (name == null || name.isBlank() || name.length() > 100) throw Problem.bad("Il faut un nom, de 100 caractères au plus.");
    checkPassword(password);
    var hash = hash(password);
    return db.tx(tx -> {
      tx.run("LOCK TABLE accounts IN SHARE ROW EXCLUSIVE MODE");
      if (tx.one("SELECT 1 FROM accounts WHERE email = ? UNION SELECT 1 FROM aliases WHERE address = ?", r -> 1, e, e) != null) throw new Problem(409, "EXISTS", "Cette adresse est déjà prise.");
      long id = tx.id("INSERT INTO accounts (email, name, password, admin) VALUES (?, ?, ?, ?) RETURNING id", e, name.strip(), hash, admin);
      Mailbox.createDefaults(tx, id);
      return id;
    });
  }
  public static void checkPassword(String p) { if (p == null || p.length() < 10 || p.length() > 200) throw Problem.bad("Le mot de passe doit avoir au moins 10 caractères."); }
  public void setPassword(long account, String password, byte[] keep) {
    checkPassword(password);
    var hash = hash(password);
    db.tx(tx -> { tx.run("UPDATE accounts SET password = ? WHERE id = ?", hash, account); return tx.run("DELETE FROM sessions WHERE account = ? AND hash <> ?", account, keep); });
  }
  public Account account(long id) { return db.one("SELECT * FROM accounts WHERE id = ?", ACCOUNT, id); }

  /** Les comptes qui reçoivent cette adresse. « prenom+achats@ » arrive chez « prenom@ ». */
  public Set<Long> receivers(String address) {
    var a = normal(address);
    int at = a.lastIndexOf('@'), plus = a.indexOf('+');
    if (at <= 0) return Set.of();
    var plain = plus > 0 && plus < at ? a.substring(0, plus) + a.substring(at) : a;
    for (var candidate : List.of(a, plain, a.substring(at))) {
      var found = new TreeSet<>(db.list("SELECT id FROM accounts WHERE email = ? UNION SELECT account FROM aliases WHERE address = ?", r -> r.getLong(1), candidate, candidate));
      if (!found.isEmpty()) return found;
    }
    return Set.of();
  }
  /** Cette personne peut-elle écrire sous cette adresse ? */
  public boolean owns(long account, String address) { return !normal(address).startsWith("@") && db.one("SELECT 1 FROM accounts WHERE id = ? AND email = ? UNION SELECT 1 FROM aliases WHERE account = ? AND address = ?", r -> true, account, normal(address), account, normal(address)) != null; }

  // Secrets

  public Account signIn(String email, String password, String origin) {
    guard(origin);
    var found = db.one("SELECT * FROM accounts WHERE email = ?", r -> new Object[] {ACCOUNT.row(r), r.getString("password")}, normal(email));
    boolean ok = matches(password == null ? "" : password, found == null ? decoy : (String) found[1]) && found != null;
    if (!ok) { attempts.failed(origin); throw new Problem(401, "WRONG", "Adresse ou mot de passe incorrect."); }
    return (Account) found[0];
  }
  private void guard(String origin) { if (attempts.blocked(origin)) throw new Problem(429, "SLOW", "Trop d'essais. Réessayez dans quelques minutes."); }
  public boolean verify(long account, String password) { return password != null && matches(password, db.one("SELECT password FROM accounts WHERE id = ?", r -> r.getString(1), account)); }

  /** Un mot de passe par logiciel de courrier. Tiré au hasard, donc une simple empreinte suffit. */
  public String addAppPassword(long account, String name) {
    if (name == null || name.isBlank() || name.length() > 80) throw Problem.bad("Il faut un nom, de 80 caractères au plus.");
    var letters = "abcdefghjkmnpqrstuvwxyz23456789";
    var out = new StringBuilder();
    for (int i = 0; i < 20; i++) out.append(i > 0 && i % 5 == 0 ? "-" : "").append(letters.charAt(RANDOM.nextInt(letters.length())));
    db.run("INSERT INTO app_passwords (account, name, hash) VALUES (?, ?, ?)", account, name.strip(), sha(out.toString().replace("-", "")));
    return out.toString();
  }
  public Account signInApp(String email, String password, String origin) {
    guard(origin);
    var found = db.one("UPDATE app_passwords p SET used = ? FROM accounts a WHERE a.id = p.account AND p.hash = ? AND a.email = ? RETURNING a.*", ACCOUNT, clock.instant(), sha(password.replaceAll("[\\s-]", "").toLowerCase(Locale.ROOT)), normal(email));
    if (found == null) { attempts.failed(origin); throw new Problem(401, "WRONG", "Adresse ou mot de passe d'application incorrect."); }
    return found;
  }

  static byte[] sha(String s) {
    try { return MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)); } catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
  }
  private static String hash(String password) { var salt = new byte[16]; RANDOM.nextBytes(salt); return ROUNDS + "$" + Base64.getEncoder().encodeToString(salt) + "$" + Base64.getEncoder().encodeToString(derive(password, salt, ROUNDS)); }
  private static boolean matches(String password, String stored) {
    var p = stored.split("\\$");
    return MessageDigest.isEqual(derive(password, Base64.getDecoder().decode(p[1]), Integer.parseInt(p[0])), Base64.getDecoder().decode(p[2]));
  }
  private static byte[] derive(String password, byte[] salt, int rounds) {
    try { return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(new PBEKeySpec(password.toCharArray(), salt, rounds, 256)).getEncoded(); } catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
  }

  // Sessions du webmail

  private static final long SESSION = 30 * 86_400L;
  public String open(long account) {
    var b = new byte[32];
    RANDOM.nextBytes(b);
    var token = Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    db.run("INSERT INTO sessions VALUES (?, ?, ?)", sha(token), account, clock.instant().plusSeconds(SESSION));
    return token;
  }
  public Account session(String token) { return token == null ? null : db.one("SELECT a.* FROM sessions s JOIN accounts a ON a.id = s.account WHERE s.hash = ? AND s.expires > ?", ACCOUNT, sha(token), clock.instant()); }
  public void close(String token) { db.run("DELETE FROM sessions WHERE hash = ?", sha(token)); }
  public static byte[] fingerprint(String token) { return sha(token); }

  /** Supprime un compte et ses messages. */
  public void delete(long id) { db.tx(tx -> { protectLastAdmin(tx, id); return tx.run("DELETE FROM accounts WHERE id = ?", id); }); }
  static void protectLastAdmin(Db.Tx tx, long id) throws SQLException {
    tx.run("LOCK TABLE accounts IN SHARE ROW EXCLUSIVE MODE");
    if (tx.one("SELECT 1 FROM accounts WHERE admin AND id <> ?", r -> 1, id) == null) throw new Problem(409, "LAST_ADMIN", "Il faut garder au moins une personne qui administre.");
  }
}
