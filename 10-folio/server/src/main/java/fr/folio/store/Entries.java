package fr.folio.store;

import fr.folio.books.Chain;
import fr.folio.core.ApiException;
import fr.folio.core.Db;
import jakarta.inject.Singleton;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;

/** Écritures : brouillons modifiables, puis validées, donc numérotées, chaînées et définitives. */
@Singleton
public class Entries {
  static final int PAGE = 50;

  /** account : numéro du compte. Montants en centimes. */
  public record LineInput(String account, String label, long debit, long credit) {}

  /** version : celle que la personne a sous les yeux, pour une modification. */
  public record Draft(String journal, LocalDate day, String piece, String label, List<LineInput> lines, Integer version, UUID key) {}

  public record Line(long id, String account, String accountName, String label, long debit, long credit, String letter) {}

  public record Entry(long id, long yearId, String journal, LocalDate day, String piece, String label, String status, int version, Integer number, OffsetDateTime postedAt, Long reverses, Long reversedBy, boolean opening, List<Line> lines) {}

  public record Page(List<Entry> items, int total) {}

  public record Filter(String status, String journal, String text) {}

  private static final String COLUMNS = "SELECT e.*, (SELECT x.id FROM entry x WHERE x.reverses = e.id) AS reversed_by FROM entry e";

  private final Db db;

  public Entries(Db db) {
    this.db = db;
  }

  public Page list(long book, long user, long year, Filter filter, int page) {
    // Un nombre cherche aussi le numéro d'écriture et le montant exact.
    var text = filter.text.strip();
    var like = "%" + text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    var number = text.matches("\\d{1,9}") ? Integer.valueOf(text) : null;
    var amount = text.matches("\\d{1,10}([.,]\\d{1,2})?") ? new java.math.BigDecimal(text.replace(',', '.')).movePointRight(2).longValue() : null;
    var where = " WHERE e.book_id = ? AND e.year_id = ? AND (? = '' OR e.status = ?) AND (? = '' OR e.journal = ?) AND (? = '' OR e.label ILIKE ? OR e.piece ILIKE ? OR e.number = ?::int OR EXISTS (SELECT 1 FROM line l JOIN ledger_account a ON a.id = l.account_id WHERE l.entry_id = e.id AND (l.debit + l.credit = ?::bigint OR a.number = ?)))";
    Object[] params = {book, year, filter.status, filter.status, filter.journal, filter.journal, text, like, like, number, amount, text};
    var paged = java.util.Arrays.copyOf(params, params.length + 2);
    paged[params.length] = PAGE;
    paged[params.length + 1] = (long) PAGE * Math.max(0, page - 1);
    return db.tx(tx -> {
      Books.require(tx, book, user, Role.READER);
      var items = tx.query(COLUMNS + where + " ORDER BY e.status, e.day DESC, e.number DESC NULLS FIRST, e.id DESC LIMIT ? OFFSET ?", Entries::map, paged);
      return new Page(withLines(tx, items), tx.one("SELECT count(*) FROM entry e" + where, r -> r.getInt(1), params).orElseThrow());
    });
  }

  private static Entry map(ResultSet r) throws SQLException {
    return new Entry(r.getLong("id"), r.getLong("year_id"), r.getString("journal"), r.getObject("day", LocalDate.class), r.getString("piece"), r.getString("label"), r.getString("status"), r.getInt("version"), r.getObject("number", Integer.class),
        r.getObject("posted_at", OffsetDateTime.class), r.getObject("reverses", Long.class), r.getObject("reversed_by", Long.class), r.getBoolean("opening"), new ArrayList<>());
  }

  private static List<Entry> withLines(Db.Tx tx, List<Entry> entries) throws SQLException {
    var byId = new HashMap<Long, Entry>();
    for (var e : entries) byId.put(e.id, e);
    tx.query("SELECT l.*, a.number, a.name FROM line l JOIN ledger_account a ON a.id = l.account_id WHERE l.entry_id = ANY (?) ORDER BY l.entry_id, l.position",
        r -> byId.get(r.getLong("entry_id")).lines.add(new Line(r.getLong("id"), r.getString("number"), r.getString("name"), r.getString("label"), r.getLong("debit"), r.getLong("credit"), r.getString("letter"))), (Object) byId.keySet().toArray(Long[]::new));
    return entries;
  }

  static Entry load(Db.Tx tx, long book, long id) throws SQLException {
    return withLines(tx, tx.query(COLUMNS + " WHERE e.id = ? AND e.book_id = ?", Entries::map, id, book)).stream().findFirst().orElseThrow(ApiException::notFound);
  }

  public Entry get(long book, long user, long id) {
    return db.tx(tx -> {
      Books.require(tx, book, user, Role.READER);
      return load(tx, book, id);
    });
  }

  public Entry create(long book, long user, Draft draft) {
    return db.tx(tx -> {
      Books.require(tx, book, user, Role.EDITOR);
      return load(tx, book, insert(tx, book, user, draft));
    });
  }

  static long insert(Db.Tx tx, long book, Long user, Draft draft) throws SQLException {
    check(draft);
    long year = Books.yearOf(tx, book, draft.day);
    Books.lockYear(tx, book, year, false);
    checkJournal(tx, book, draft.journal);
    var id = tx.one("INSERT INTO entry (book_id, year_id, journal, day, piece, label, created_by, client_key) VALUES (?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (book_id, client_key) DO NOTHING RETURNING id", r -> r.getLong(1),
        book, year, draft.journal, draft.day, draft.piece.strip(), draft.label.strip(), user, draft.key);
    if (id.isEmpty()) return tx.one("SELECT id FROM entry WHERE book_id = ? AND client_key = ?", r -> r.getLong(1), book, draft.key).orElseThrow();
    insertLines(tx, book, id.get(), draft.lines);
    return id.get();
  }

  private static void insertLines(Db.Tx tx, long book, long entry, List<LineInput> lines) throws SQLException {
    int position = 0;
    for (var l : lines) tx.update("INSERT INTO line (book_id, entry_id, position, account_id, label, debit, credit) VALUES (?, ?, ?, ?, ?, ?, ?)", book, entry, ++position, Books.accountId(tx, book, l.account), l.label == null ? "" : l.label.strip(), l.debit, l.credit);
  }

  private static void check(Draft d) {
    if (d.journal == null || d.day == null || d.piece == null || d.label == null || d.lines == null) throw ApiException.invalid("Il manque une information.");
    if (d.label.isBlank() || d.label.length() > 200) throw ApiException.invalid("Donnez un libellé de 200 caractères au plus.");
    if (d.piece.length() > 50) throw ApiException.invalid("La référence de pièce fait 50 caractères au plus.");
    if (d.lines.isEmpty() || d.lines.size() > 500) throw ApiException.invalid("Une écriture a entre 1 et 500 lignes.");
    for (var l : d.lines) {
      if (l == null || l.account == null) throw ApiException.invalid("Choisissez un compte pour chaque ligne.");
      if (l.label != null && l.label.length() > 200) throw ApiException.invalid("Un libellé fait 200 caractères au plus.");
      if (l.debit < 0 || l.credit < 0 || l.debit == 0 == (l.credit == 0) || l.debit + l.credit > 10_000_000_000_000L) throw ApiException.invalid("Chaque ligne a un montant positif, au débit ou au crédit.");
    }
  }

  private static void checkJournal(Db.Tx tx, long book, String journal) throws SQLException {
    if (tx.one("SELECT 1 FROM journal WHERE book_id = ? AND code = ?", r -> r.getInt(1), book, journal).isEmpty()) throw ApiException.invalid("Ce journal n'existe pas.");
  }

  public Entry update(long book, long user, long id, Draft draft) {
    check(draft);
    return db.tx(tx -> {
      Books.require(tx, book, user, Role.EDITOR);
      long year = Books.yearOf(tx, book, draft.day);
      Books.lockYear(tx, book, year, false);
      checkJournal(tx, book, draft.journal);
      var version = lockDraft(tx, book, id);
      if (draft.version == null || draft.version != version) throw new ApiException(409, "STALE", "Quelqu'un a modifié cette écriture entre-temps. Rouvrez-la pour voir sa version.");
      tx.update("DELETE FROM line WHERE entry_id = ?", id);
      insertLines(tx, book, id, draft.lines);
      tx.update("UPDATE entry SET year_id = ?, journal = ?, day = ?, piece = ?, label = ?, version = version + 1 WHERE id = ?", year, draft.journal, draft.day, draft.piece.strip(), draft.label.strip(), id);
      return load(tx, book, id);
    });
  }

  private static int lockDraft(Db.Tx tx, long book, long id) throws SQLException {
    record State(boolean posted, int version) {}
    var state = tx.one("SELECT status, version FROM entry WHERE id = ? AND book_id = ? FOR UPDATE", r -> new State(r.getString(1).equals("POSTED"), r.getInt(2)), id, book).orElseThrow(ApiException::notFound);
    if (state.posted) throw new ApiException(409, "POSTED", "Cette écriture est validée : elle ne change plus. Vous pouvez l'annuler par une écriture inverse.");
    return state.version;
  }

  public void delete(long book, long user, long id) {
    db.tx(tx -> {
      Books.require(tx, book, user, Role.EDITOR);
      lockDraft(tx, book, id);
      return tx.update("DELETE FROM entry WHERE id = ?", id);
    });
  }

  /** Valide des brouillons d'un même exercice, dans l'ordre des dates : tous, ou aucun. */
  public int post(long book, long user, long year, List<Long> ids) {
    if (ids.isEmpty() || ids.size() > 5_000) throw ApiException.invalid("Choisissez entre 1 et 5 000 écritures.");
    return db.tx(tx -> {
      Books.require(tx, book, user, Role.EDITOR);
      return post(tx, Books.lockYear(tx, book, year, true), ids);
    });
  }

  /** L'exercice doit être verrouillé : les numéros se suivent sans trou, même si plusieurs personnes valident ensemble. */
  static int post(Db.Tx tx, Books.OpenYear year, List<Long> ids) throws SQLException {
    var wanted = ids.stream().distinct().toArray(Long[]::new);
    tx.query("SELECT id FROM entry WHERE id = ANY (?) AND year_id = ? ORDER BY id FOR UPDATE", r -> r.getLong(1), wanted, year.id());
    var entries = withLines(tx, tx.query(COLUMNS + " WHERE e.id = ANY (?) AND e.year_id = ? ORDER BY e.day, e.id", Entries::map, wanted, year.id()));
    if (entries.size() != wanted.length) throw ApiException.notFound();
    int number = year.lastNumber();
    var hash = year.lastHash();
    var now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
    for (var e : entries) {
      if (!e.status.equals("DRAFT")) throw new ApiException(409, "POSTED", "« " + e.label + " » est déjà validée.");
      long debit = e.lines.stream().mapToLong(Line::debit).sum();
      long credit = e.lines.stream().mapToLong(Line::credit).sum();
      if (debit != credit || e.lines.size() < 2) throw ApiException.invalid("« " + e.label + " » n'est pas équilibrée : débit " + euros(debit) + ", crédit " + euros(credit) + ".");
      hash = Chain.next(hash, new Chain.Entry(++number, e.journal, e.day, e.piece, e.label, now, e.reverses, e.opening, e.lines.stream().map(l -> new Chain.Line(l.account, l.label, l.debit, l.credit)).toList()));
      tx.update("UPDATE entry SET status = 'POSTED', number = ?, posted_at = ?, hash = ? WHERE id = ?", number, now.atOffset(ZoneOffset.UTC), hash, e.id);
      // À chaque écriture : la base vérifie que chaque numéro suit le précédent.
      tx.update("UPDATE fiscal_year SET last_number = ?, last_hash = ? WHERE id = ?", number, hash, year.id());
    }
    return entries.size();
  }

  static String euros(long cents) {
    return String.format(java.util.Locale.FRANCE, "%,.2f €", cents / 100.0);
  }

  /** Une écriture validée ne se corrige que par son inverse. */
  public Entry reverse(long book, long user, long id, LocalDate day) {
    return db.tx(tx -> {
      Books.require(tx, book, user, Role.EDITOR);
      var year = Books.lockYear(tx, book, Books.yearOf(tx, book, day), true);
      tx.one("SELECT id FROM entry WHERE id = ? AND book_id = ? FOR UPDATE", r -> r.getLong(1), id, book); // une seule annulation à la fois
      var e = load(tx, book, id);
      if (!e.status.equals("POSTED")) throw ApiException.invalid("Ce brouillon n'est pas validé : modifiez-le ou supprimez-le.");
      if (e.opening) throw ApiException.invalid("Les à-nouveaux viennent de la clôture : ils ne s'annulent pas.");
      if (e.reversedBy != null) throw new ApiException(409, "REVERSED", "Cette écriture est déjà annulée.");
      if (day.isBefore(e.day)) throw ApiException.invalid("L'annulation ne peut pas être datée avant l'écriture d'origine.");
      var label = "Annulation : " + e.label;
      long inverse = insert(tx, book, user, new Draft(e.journal, day, e.piece, label.length() > 200 ? label.substring(0, 200) : label, e.lines.stream().map(l -> new LineInput(l.account, l.label, l.credit, l.debit)).toList(), null, null));
      tx.update("UPDATE entry SET reverses = ? WHERE id = ?", id, inverse);
      post(tx, year, List.of(inverse));
      return load(tx, book, inverse);
    });
  }
}
