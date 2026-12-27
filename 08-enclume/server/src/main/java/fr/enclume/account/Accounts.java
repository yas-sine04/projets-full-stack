package fr.enclume.account;

import fr.enclume.ApiException;
import fr.enclume.Settings;
import fr.enclume.Tokens;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

@Service
public class Accounts {
  public static final int SESSION_DAYS = 14;
  /** Premiers segments d'adresse utilisés par l'application. */
  private static final Set<String> RESERVED = Set.of("api", "git", "assets", "actuator", "reglages", "notifications", "nouveau", "connexion", "enclume");

  public record Token(long id, String name, boolean canWrite, OffsetDateTime createdAt, OffsetDateTime usedAt) {}

  private record Secret(long id, String username, String name, String passwordHash) {}

  private record TokenOwner(long id, String username, String name, boolean canWrite) {}

  private final JdbcClient db;
  private final BCryptPasswordEncoder passwords;
  private final String decoy;

  Accounts(JdbcClient db, Settings settings) {
    this.db = db;
    this.passwords = new BCryptPasswordEncoder(settings.bcryptCost());
    this.decoy = passwords.encode("leurre");
  }

  public Account register(String username, String email, String name, String password) {
    username = username.strip().toLowerCase(Locale.ROOT);
    email = email.strip();
    name = name.strip();
    if (!username.matches("[a-z0-9]([a-z0-9-]{0,37}[a-z0-9])?")) throw ApiException.invalid("L'identifiant se compose de lettres sans accent, de chiffres et de tirets (39 au plus).");
    if (RESERVED.contains(username)) throw ApiException.conflict("Cet identifiant est réservé.");
    if (!email.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+") || email.length() > 254) throw ApiException.invalid("Adresse e-mail invalide.");
    if (name.isEmpty() || name.length() > 60 || !name.matches("[^<>\\p{Cntrl}]*")) throw ApiException.invalid("Indiquez un nom de 60 caractères au plus, sans chevrons.");
    if (password.length() < 10) throw ApiException.invalid("Le mot de passe doit contenir au moins 10 caractères.");
    // Au-delà, bcrypt ignorerait la fin.
    if (password.getBytes(StandardCharsets.UTF_8).length > 72) throw ApiException.invalid("Le mot de passe est trop long (72 octets au plus).");
    try {
      long id = db.sql("INSERT INTO account (username, email, name, password_hash) VALUES (?, ?, ?, ?) RETURNING id")
          .params(username, email, name, passwords.encode(password)).query(Long.class).single();
      return new Account(id, username, name);
    } catch (DuplicateKeyException e) {
      throw ApiException.conflict("Cet identifiant ou cette adresse e-mail a déjà un compte.");
    }
  }

  public Account authenticate(String login, String password) {
    var found = db.sql("SELECT id, username, name, password_hash FROM account WHERE username = lower(?) OR lower(email) = lower(?)")
        .params(login.strip(), login.strip()).query(Secret.class).optional();
    // Le même travail est fait pour un compte inconnu : la durée ne trahit rien.
    boolean valid = password.getBytes(StandardCharsets.UTF_8).length <= 72 && passwords.matches(password, found.map(Secret::passwordHash).orElse(decoy));
    if (!valid || found.isEmpty()) throw new ApiException(401, "BAD_CREDENTIALS", "Identifiant ou mot de passe incorrect.");
    return new Account(found.get().id(), found.get().username(), found.get().name());
  }

  public String openSession(Account account) {
    var token = Tokens.create("");
    db.sql("INSERT INTO session VALUES (?, ?, now() + make_interval(days => ?))").params(Tokens.hash(token), account.id(), SESSION_DAYS).update();
    return token;
  }

  public void closeSession(String token) {
    db.sql("DELETE FROM session WHERE token_hash = ?").param(Tokens.hash(token)).update();
  }

  public Optional<Account> bySession(String token) {
    return db.sql("SELECT a.id, a.username, a.name FROM session s JOIN account a ON a.id = s.account_id WHERE s.token_hash = ? AND s.expires_at > now()")
        .param(Tokens.hash(token)).query(Account.class).optional();
  }

  public Optional<Viewer> byToken(String token) {
    var found = db.sql("SELECT a.id, a.username, a.name, t.can_write FROM access_token t JOIN account a ON a.id = t.account_id WHERE t.token_hash = ?")
        .param(Tokens.hash(token)).query(TokenOwner.class).optional();
    if (found.isPresent()) db.sql("UPDATE access_token SET used_at = now() WHERE token_hash = ? AND (used_at IS NULL OR used_at < now() - interval '1 minute')").param(Tokens.hash(token)).update();
    return found.map(t -> new Viewer(new Account(t.id(), t.username(), t.name()), true, t.canWrite()));
  }

  public String createToken(Account account, String name, boolean canWrite) {
    if (name.isBlank() || name.length() > 60) throw ApiException.invalid("Nommez le jeton (60 caractères au plus).");
    var token = Tokens.create("enc_");
    db.sql("INSERT INTO access_token (account_id, name, token_hash, can_write) VALUES (?, ?, ?, ?)").params(account.id(), name.strip(), Tokens.hash(token), canWrite).update();
    return token;
  }

  public List<Token> tokens(Account account) {
    return db.sql("SELECT id, name, can_write, created_at, used_at FROM access_token WHERE account_id = ? ORDER BY id DESC").param(account.id()).query(Token.class).list();
  }

  public void deleteToken(Account account, long id) {
    db.sql("DELETE FROM access_token WHERE account_id = ? AND id = ?").params(account.id(), id).update();
  }

  public Account byUsername(String username) {
    return db.sql("SELECT id, username, name FROM account WHERE username = lower(?)").param(username.strip()).query(Account.class).optional()
        .orElseThrow(() -> ApiException.notFound("Aucun compte ne porte l'identifiant « " + username.strip() + " »."));
  }

  @Scheduled(fixedDelay = 3_600_000)
  void purgeSessions() {
    db.sql("DELETE FROM session WHERE expires_at < now()").update();
  }
}
