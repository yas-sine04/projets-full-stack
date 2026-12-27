package fr.sesame.account;

import fr.sesame.Core;
import fr.sesame.crypto.Passwords;
import fr.sesame.web.Problem;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.jdbi.v3.core.Handle;

public final class Users {
  private static final Pattern EMAIL = Pattern.compile("[^\\s@<>\"']+@[^\\s@<>\"']+\\.[^\\s@<>\"'.]+");
  private static final String SELECT = "SELECT id, email, name, password, admin, disabled, created_at, ARRAY(SELECT g.name FROM members m JOIN groups g ON g.id = m.group_id WHERE m.user_id = users.id ORDER BY g.name) AS groups FROM users WHERE ";

  public record User(UUID id, String email, String name, String password, boolean admin, boolean disabled, Instant createdAt, List<String> groups) {}

  private Users() {}

  public static Optional<User> byId(Handle h, UUID id) { return h.createQuery(SELECT + "id = :id").bind("id", id).mapTo(User.class).findOne(); }

  static Optional<User> byEmail(Handle h, String email) { return h.createQuery(SELECT + "lower(email) = lower(:email)").bind("email", email.strip()).mapTo(User.class).findOne(); }

  static List<User> all(Handle h) { return h.createQuery(SELECT + "true ORDER BY lower(name), id").mapTo(User.class).list(); }

  static String name(String name) {
    String n = name == null ? "" : name.strip();
    if (n.isEmpty() || n.length() > 80) throw Problem.invalid("Indiquez un nom de 80 caractères au plus.");
    return n;
  }

  static String email(String email) {
    String e = email == null ? "" : email.strip();
    if (e.length() > 200 || !EMAIL.matcher(e).matches()) throw Problem.invalid("Cette adresse e-mail n'est pas valide.");
    return e;
  }

  public static UUID create(Handle h, Core core, String email, String name, String password, boolean admin) {
    UUID id = UUID.randomUUID();
    int added = h.createUpdate("INSERT INTO users (id, email, name, password, admin, created_at) VALUES (:id, :email, :name, :password, :admin, :now) ON CONFLICT DO NOTHING")
      .bind("id", id).bind("email", email(email)).bind("name", name(name)).bind("password", password == null ? null : Passwords.hash(password)).bind("admin", admin).bind("now", core.now()).execute();
    if (added == 0) throw new Problem(409, "EXISTS", "Un compte utilise déjà cette adresse.");
    return id;
  }

  public static void firstAdmin(Core core, String email, String password) {
    if (email.isBlank()) return;
    core.db().useTransaction(h -> {
      if (byEmail(h, email).isPresent()) return;
      String weakness = Passwords.weakness(password, email);
      if (weakness != null) throw new IllegalArgumentException("ADMIN_PASSWORD : " + weakness);
      create(h, core, email, "Administration", password, true);
    });
  }
}
