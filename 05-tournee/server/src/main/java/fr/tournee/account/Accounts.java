package fr.tournee.account;

import fr.tournee.Db;
import jakarta.enterprise.context.ApplicationScoped;
import java.util.Optional;

@ApplicationScoped
public class Accounts {
  record Account(long id, String email) {}

  private record Credentials(Account account, String hash) {}

  private final Db db;
  private final Passwords passwords;

  Accounts(Db db, Passwords passwords) {
    this.db = db;
    this.passwords = passwords;
  }

  /** Crée le compte et renvoie son identifiant, ou rien si l'adresse est déjà prise. */
  public Optional<Long> createIfMissing(String email, String password) {
    return db.query("INSERT INTO account (email, password_hash) VALUES (?, ?) ON CONFLICT DO NOTHING RETURNING id", r -> r.getLong(1), email, passwords.hash(password))
        .stream().findFirst();
  }

  Optional<Account> authenticate(String email, String password) {
    var found = db.query("SELECT id, email, password_hash FROM account WHERE lower(email) = lower(?)",
        r -> new Credentials(new Account(r.getLong(1), r.getString(2)), r.getString(3)), email).stream().findFirst();
    boolean valid = passwords.matches(password, found.map(Credentials::hash).orElse(null));
    return found.filter(c -> valid).map(Credentials::account);
  }
}
