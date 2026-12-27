package fr.folio.store;

import fr.folio.books.Chart;
import fr.folio.books.Fec;
import fr.folio.core.ApiException;
import fr.folio.core.Db;
import jakarta.inject.Singleton;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

/** Comptabilités, personnes qui y ont accès, exercices et plan de comptes. */
@Singleton
public class Books {
  public record Summary(long id, String name, Role role) {}

  public record Year(long id, LocalDate starts, LocalDate ends, OffsetDateTime closedAt, int posted, int drafts) {}

  public record LedgerAccount(long id, String number, String name) {}

  public record Journal(String code, String name) {}

  public record Detail(long id, String name, String siren, Role role, List<Year> years, List<LedgerAccount> accounts, List<Journal> journals) {}

  public record Member(long id, String name, String email, Role role) {}

  /** Exercice verrouillé pour la durée de la transaction. */
  record OpenYear(long id, long book, LocalDate starts, LocalDate ends, boolean closed, int lastNumber, byte[] lastHash) {}

  private final Db db;

  public Books(Db db) {
    this.db = db;
  }

  /** À appeler dans la transaction de l'action elle-même. Sans aucun droit, la comptabilité n'existe pas. */
  static Role require(Db.Tx tx, long book, long user, Role wanted) throws SQLException {
    var role = tx.one("SELECT role FROM member WHERE book_id = ? AND account_id = ?", r -> Role.valueOf(r.getString(1)), book, user).orElseThrow(ApiException::notFound);
    if (role.compareTo(wanted) < 0) throw new ApiException(403, "FORBIDDEN", "Votre rôle dans cette comptabilité ne le permet pas.");
    return role;
  }

  /** forUpdate : seul à écrire dans l'exercice. Sinon, empêche seulement qu'il soit clos entre-temps. */
  static OpenYear lockYear(Db.Tx tx, long book, long year, boolean forUpdate) throws SQLException {
    var found = tx.one("SELECT * FROM fiscal_year WHERE id = ? AND book_id = ? FOR " + (forUpdate ? "UPDATE" : "SHARE"),
        r -> new OpenYear(r.getLong("id"), r.getLong("book_id"), r.getObject("starts", LocalDate.class), r.getObject("ends", LocalDate.class), r.getObject("closed_at") != null, r.getInt("last_number"), r.getBytes("last_hash")), year, book).orElseThrow(ApiException::notFound);
    if (found.closed) throw new ApiException(409, "CLOSED", "Cet exercice est clos : il ne change plus.");
    return found;
  }

  static long yearOf(Db.Tx tx, long book, LocalDate day) throws SQLException {
    return tx.one("SELECT id FROM fiscal_year WHERE book_id = ? AND ? BETWEEN starts AND ends", r -> r.getLong(1), book, day).orElseThrow(() -> ApiException.invalid("Aucun exercice ne contient cette date."));
  }

  static long accountId(Db.Tx tx, long book, String number) throws SQLException {
    return tx.one("SELECT id FROM ledger_account WHERE book_id = ? AND number = ?", r -> r.getLong(1), book, number).orElseThrow(() -> ApiException.invalid("Le compte " + number + " n'existe pas dans ce plan de comptes."));
  }

  public List<Summary> list(long user) {
    return db.tx(tx -> tx.query("SELECT b.id, b.name, m.role FROM member m JOIN book b ON b.id = m.book_id WHERE m.account_id = ? ORDER BY lower(b.name), b.id", r -> new Summary(r.getLong(1), r.getString(2), Role.valueOf(r.getString(3))), user));
  }

  public long create(long user, String name, String siren, LocalDate starts, LocalDate ends) {
    var clean = name(name);
    var number = siren(siren);
    checkYear(starts, ends);
    return db.tx(tx -> {
      long id = tx.one("INSERT INTO book (name, siren) VALUES (?, ?) RETURNING id", r -> r.getLong(1), clean, number).orElseThrow();
      tx.update("INSERT INTO member VALUES (?, ?, 'OWNER')", id, user);
      tx.update("INSERT INTO fiscal_year (book_id, starts, ends) VALUES (?, ?, ?)", id, starts, ends);
      tx.update("INSERT INTO ledger_account (book_id, number, name) SELECT ?, * FROM unnest(?::text[], ?::text[])", id, Chart.ACCOUNTS.keySet().toArray(String[]::new), Chart.ACCOUNTS.values().toArray(String[]::new));
      tx.update("INSERT INTO journal SELECT ?, * FROM unnest(?::text[], ?::text[])", id, Chart.JOURNALS.keySet().toArray(String[]::new), Chart.JOURNALS.values().toArray(String[]::new));
      return id;
    });
  }

  public Detail get(long id, long user) {
    return db.tx(tx -> {
      var role = require(tx, id, user, Role.READER);
      var years = tx.query("SELECT y.*, (SELECT count(*) FROM entry e WHERE e.year_id = y.id AND e.status = 'DRAFT') AS drafts FROM fiscal_year y WHERE book_id = ? ORDER BY starts DESC",
          r -> new Year(r.getLong("id"), r.getObject("starts", LocalDate.class), r.getObject("ends", LocalDate.class), r.getObject("closed_at", OffsetDateTime.class), r.getInt("last_number"), r.getInt("drafts")), id);
      var accounts = tx.query("SELECT id, number, name FROM ledger_account WHERE book_id = ? ORDER BY number", r -> new LedgerAccount(r.getLong(1), r.getString(2), r.getString(3)), id);
      var journals = tx.query("SELECT code, name FROM journal WHERE book_id = ? ORDER BY code", r -> new Journal(r.getString(1), r.getString(2)), id);
      return tx.one("SELECT name, siren FROM book WHERE id = ?", r -> new Detail(id, r.getString(1), r.getString(2), role, years, accounts, journals), id).orElseThrow(ApiException::notFound);
    });
  }

  public void edit(long id, long user, String name, String siren) {
    var clean = name(name);
    var number = siren(siren);
    db.tx(tx -> {
      require(tx, id, user, Role.OWNER);
      return tx.update("UPDATE book SET name = ?, siren = ? WHERE id = ?", clean, number, id);
    });
  }

  /** Une comptabilité doit être conservée dix ans : on ne supprime que celle où rien n'a été validé. */
  public void delete(long id, long user) {
    db.tx(tx -> {
      require(tx, id, user, Role.OWNER);
      tx.query("SELECT id FROM fiscal_year WHERE book_id = ? FOR UPDATE", r -> r.getLong(1), id);
      if (tx.one("SELECT 1 FROM fiscal_year WHERE book_id = ? AND last_number > 0", r -> r.getInt(1), id).isPresent()) throw new ApiException(409, "HAS_POSTED", "Cette comptabilité contient des écritures validées : elle doit être conservée.");
      tx.update("DELETE FROM entry WHERE book_id = ?", id);
      return tx.update("DELETE FROM book WHERE id = ?", id);
    });
  }

  private static String name(String name) {
    if (name.isBlank() || name.strip().length() > 100) throw ApiException.invalid("Donnez un nom de 100 caractères au plus.");
    return name.strip();
  }

  private static String siren(String siren) {
    if (siren == null || siren.isBlank()) return null;
    var digits = siren.replaceAll("\\s", "");
    if (!Fec.validSiren(digits)) throw ApiException.invalid("Ce numéro SIREN n'est pas valide : vérifiez ses 9 chiffres.");
    return digits;
  }

  private static void checkYear(LocalDate starts, LocalDate ends) {
    if (starts.getYear() < 1990 || ends.getYear() > 2100 || !ends.isAfter(starts)) throw ApiException.invalid("Dates d'exercice invalides.");
    if (ends.isAfter(starts.plusMonths(24).minusDays(1))) throw ApiException.invalid("Un exercice dure 24 mois au plus.");
  }

  /** L'exercice suivant, d'un an, commence le lendemain du dernier. */
  public long addYear(long book, long user) {
    return db.tx(tx -> {
      require(tx, book, user, Role.EDITOR);
      return nextYear(tx, book);
    });
  }

  static long nextYear(Db.Tx tx, long book) throws SQLException {
    tx.one("SELECT id FROM book WHERE id = ? FOR UPDATE", r -> r.getLong(1), book);
    var starts = tx.one("SELECT max(ends) FROM fiscal_year WHERE book_id = ?", r -> r.getObject(1, LocalDate.class), book).orElseThrow().plusDays(1);
    checkYear(starts, starts.plusYears(1).minusDays(1));
    return tx.one("INSERT INTO fiscal_year (book_id, starts, ends) VALUES (?, ?, ?) RETURNING id", r -> r.getLong(1), book, starts, starts.plusYears(1).minusDays(1)).orElseThrow();
  }

  public void addAccount(long book, long user, String number, String name) {
    if (!number.matches("[1-7][0-9]{2,9}")) throw ApiException.invalid("Un numéro de compte a 3 à 10 chiffres et commence par 1 à 7.");
    var clean = name(name);
    db.tx(tx -> {
      require(tx, book, user, Role.EDITOR);
      if (tx.update("INSERT INTO ledger_account (book_id, number, name) VALUES (?, ?, ?) ON CONFLICT DO NOTHING", book, number, clean) == 0) throw new ApiException(409, "EXISTS", "Le compte " + number + " existe déjà.");
      return null;
    });
  }

  public void renameAccount(long book, long user, String number, String name) {
    var clean = name(name);
    db.tx(tx -> {
      require(tx, book, user, Role.EDITOR);
      return tx.update("UPDATE ledger_account SET name = ? WHERE id = ?", clean, accountId(tx, book, number));
    });
  }

  // Personnes

  public List<Member> members(long id, long user) {
    return db.tx(tx -> {
      require(tx, id, user, Role.READER);
      return tx.query("SELECT a.id, a.name, a.email, m.role FROM member m JOIN account a ON a.id = m.account_id WHERE m.book_id = ? ORDER BY m.role <> 'OWNER', lower(a.name), a.id", r -> new Member(r.getLong(1), r.getString(2), r.getString(3), Role.valueOf(r.getString(4))), id);
    });
  }

  public void setMember(long id, long user, String email, Role role) {
    if (role == null || role == Role.OWNER) throw ApiException.invalid("Choisissez la lecture ou la saisie.");
    db.tx(tx -> {
      require(tx, id, user, Role.OWNER);
      long member = tx.one("SELECT id FROM account WHERE lower(email) = lower(?)", r -> r.getLong(1), email.strip()).orElseThrow(() -> ApiException.invalid("Personne n'a de compte avec cette adresse."));
      if (member == user) throw ApiException.invalid("Vous êtes déjà propriétaire.");
      return tx.update("INSERT INTO member VALUES (?, ?, ?) ON CONFLICT (book_id, account_id) DO UPDATE SET role = excluded.role", id, member, role.name());
    });
  }

  /** Le propriétaire retire quelqu'un, ou une personne se retire elle-même. */
  public void removeMember(long id, long user, long member) {
    db.tx(tx -> {
      require(tx, id, user, member == user ? Role.READER : Role.OWNER);
      if (tx.update("DELETE FROM member WHERE book_id = ? AND account_id = ? AND role <> 'OWNER'", id, member) == 0) throw ApiException.invalid("Le propriétaire ne peut pas être retiré.");
      return null;
    });
  }

  Optional<String> siren(Db.Tx tx, long book) throws SQLException {
    return tx.one("SELECT coalesce(siren, '') FROM book WHERE id = ?", r -> r.getString(1), book).filter(s -> !s.isEmpty());
  }
}
