package fr.loupe.library;

import fr.loupe.ApiException;
import fr.loupe.Db;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** Collections de documents et droits de chacun. */
public class Collections {
  public record Summary(long id, String name, Role role, int documents) {}

  public record Member(long id, String name, String email, Role role) {}

  private final Db db;

  public Collections(Db db) {
    this.db = db;
  }

  /** À appeler dans la transaction de l'action elle-même. Sans aucun droit, la collection n'existe pas. */
  static void require(Db.Tx tx, long collection, long account, Role wanted) throws SQLException {
    var role = tx.one("SELECT role FROM member WHERE collection_id = ? AND account_id = ?", r -> Role.valueOf(r.getString(1)), collection, account).orElseThrow(ApiException::notFound);
    if (role.compareTo(wanted) < 0) throw new ApiException(403, "FORBIDDEN", "Votre rôle dans cette collection ne le permet pas.");
  }

  public List<Summary> list(long account) {
    return db.tx(tx -> tx.query("SELECT c.id, c.name, m.role, (SELECT count(*) FROM document d WHERE d.collection_id = c.id) FROM member m JOIN collection c ON c.id = m.collection_id WHERE m.account_id = ? ORDER BY lower(c.name), c.id",
        r -> new Summary(r.getLong(1), r.getString(2), Role.valueOf(r.getString(3)), r.getInt(4)), account));
  }

  /** Collections que cette personne peut lire, avec leur nom. */
  public Map<Long, String> visible(long account) {
    return list(account).stream().collect(Collectors.toMap(Summary::id, Summary::name));
  }

  public long create(long account, String name) {
    var clean = name(name);
    return db.tx(tx -> {
      long id = tx.one("INSERT INTO collection (owner_id, name) VALUES (?, ?) RETURNING id", r -> r.getLong(1), account, clean).orElseThrow();
      tx.update("INSERT INTO member VALUES (?, ?, 'OWNER')", id, account);
      return id;
    });
  }

  public void rename(long id, long account, String name) {
    var clean = name(name);
    db.tx(tx -> {
      require(tx, id, account, Role.OWNER);
      return tx.update("UPDATE collection SET name = ? WHERE id = ?", clean, id);
    });
  }

  private static String name(String name) {
    if (name.isBlank() || name.strip().length() > 80) throw ApiException.invalid("Donnez un nom de 80 caractères au plus.");
    return name.strip();
  }

  public void delete(long id, long account) {
    db.tx(tx -> {
      require(tx, id, account, Role.OWNER);
      return tx.update("DELETE FROM collection WHERE id = ?", id);
    });
  }

  public List<Member> members(long id, long account) {
    return db.tx(tx -> {
      require(tx, id, account, Role.READER);
      return tx.query("SELECT a.id, a.name, a.email, m.role FROM member m JOIN account a ON a.id = m.account_id WHERE m.collection_id = ? ORDER BY m.role <> 'OWNER', lower(a.name), a.id",
          r -> new Member(r.getLong(1), r.getString(2), r.getString(3), Role.valueOf(r.getString(4))), id);
    });
  }

  public void setMember(long id, long account, String email, Role role) {
    if (role == null || role == Role.OWNER) throw ApiException.invalid("Choisissez la lecture ou la modification.");
    db.tx(tx -> {
      require(tx, id, account, Role.OWNER);
      long member = tx.one("SELECT id FROM account WHERE lower(email) = lower(?)", r -> r.getLong(1), email.strip()).orElseThrow(() -> ApiException.invalid("Personne n'a de compte avec cette adresse."));
      if (member == account) throw ApiException.invalid("Vous êtes déjà propriétaire de cette collection.");
      return tx.update("INSERT INTO member VALUES (?, ?, ?) ON CONFLICT (collection_id, account_id) DO UPDATE SET role = excluded.role", id, member, role.name());
    });
  }

  /** Le propriétaire retire quelqu'un, ou une personne se retire elle-même. */
  public void removeMember(long id, long account, long member) {
    db.tx(tx -> {
      require(tx, id, account, member == account ? Role.READER : Role.OWNER);
      if (tx.update("DELETE FROM member WHERE collection_id = ? AND account_id = ? AND role <> 'OWNER'", id, member) == 0) throw ApiException.invalid("Le propriétaire ne peut pas être retiré.");
      return null;
    });
  }
}
