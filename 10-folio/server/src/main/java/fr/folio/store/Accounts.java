package fr.folio.store;

import fr.folio.core.ApiException;
import fr.folio.core.Db;
import fr.folio.core.Tokens;
import io.micronaut.context.annotation.Value;
import jakarta.inject.Singleton;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.regex.Pattern;

/** Comptes et sessions. */
@Singleton
public class Accounts {
  public static final int SESSION_DAYS = 14;
  private static final Pattern EMAIL = Pattern.compile("[^@\\s]+@[^@\\s]+\\.[^@\\s]+");

  public record Account(long id, String email, String name) {}

  private record Credentials(Account account, String hash) {}

  private final Db db;
  private final Passwords passwords;

  public Accounts(Db db, @Value("${folio.password-iterations}") int iterations) {
    this.db = db;
    this.passwords = new Passwords(iterations);
  }

  public Account register(String email, String name, String password) {
    if (email.length() > 254 || !EMAIL.matcher(email.strip()).matches()) throw ApiException.invalid("Adresse e-mail invalide.");
    if (name.isBlank() || name.length() > 60) throw ApiException.invalid("Indiquez votre nom, en 60 caractères au plus.");
    if (password.length() < 10) throw ApiException.invalid("Le mot de passe doit contenir au moins 10 caractères.");
    if (password.getBytes(StandardCharsets.UTF_8).length > 800) throw ApiException.invalid("Le mot de passe est trop long.");
    var hash = passwords.hash(password);
    return db.tx(tx -> tx.one("INSERT INTO account (email, name, password_hash) VALUES (?, ?, ?) ON CONFLICT DO NOTHING RETURNING id, email, name",
        r -> new Account(r.getLong(1), r.getString(2), r.getString(3)), email.strip(), name.strip(), hash))
        .orElseThrow(() -> new ApiException(409, "EMAIL_TAKEN", "Un compte existe déjà avec cette adresse."));
  }

  public Account authenticate(String email, String password) {
    var found = db.tx(tx -> tx.one("SELECT id, email, name, password_hash FROM account WHERE lower(email) = lower(?)",
        r -> new Credentials(new Account(r.getLong(1), r.getString(2), r.getString(3)), r.getString(4)), email.strip()));
    boolean valid = password.length() <= 800 && passwords.matches(password, found.map(Credentials::hash).orElse(null));
    return found.filter(c -> valid).map(Credentials::account).orElseThrow(() -> new ApiException(401, "BAD_CREDENTIALS", "Adresse ou mot de passe incorrect."));
  }

  public String openSession(Account account) {
    var token = Tokens.create();
    db.tx(tx -> tx.update("INSERT INTO session VALUES (?, ?, now() + make_interval(days => ?))", Tokens.hash(token), account.id(), SESSION_DAYS));
    return token;
  }

  public Optional<Account> bySession(String token) {
    if (token == null) return Optional.empty();
    return db.tx(tx -> tx.one("SELECT a.id, a.email, a.name FROM session s JOIN account a ON a.id = s.account_id WHERE s.token_hash = ? AND s.expires_at > now()",
        r -> new Account(r.getLong(1), r.getString(2), r.getString(3)), Tokens.hash(token)));
  }

  public void closeSession(String token) {
    db.tx(tx -> tx.update("DELETE FROM session WHERE token_hash = ?", Tokens.hash(token)));
  }

  public void purge() {
    db.tx(tx -> tx.update("DELETE FROM session WHERE expires_at <= now()"));
  }
}
