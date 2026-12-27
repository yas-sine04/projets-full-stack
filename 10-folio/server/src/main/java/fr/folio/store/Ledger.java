package fr.folio.store;

import fr.folio.bank.Matcher;
import fr.folio.books.Letters;
import fr.folio.core.ApiException;
import fr.folio.core.Db;
import jakarta.inject.Singleton;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** Détail d'un compte, et lettrage : quelles factures sont réglées par quels paiements. */
@Singleton
public class Ledger {
  /** balance : solde après cette ligne. */
  public record Row(long id, long entryId, Integer number, String journal, LocalDate day, String piece, String label, long debit, long credit, String letter, long balance) {}

  /** suggestions : groupes de lignes à lettrer ensemble. */
  public record Detail(String number, String name, List<Row> rows, long debit, long credit, List<List<Long>> suggestions) {}

  private final Db db;

  public Ledger(Db db) {
    this.db = db;
  }

  static boolean lettered(String account) {
    return account.startsWith("4");
  }

  public Detail get(long book, long user, long year, String number, boolean drafts) {
    return db.tx(tx -> {
      Books.require(tx, book, user, Role.READER);
      Years.requireYear(tx, book, year);
      long account = tx.one("SELECT id FROM ledger_account WHERE book_id = ? AND number = ?", r -> r.getLong(1), book, number).orElseThrow(ApiException::notFound);
      var name = tx.one("SELECT name FROM ledger_account WHERE id = ?", r -> r.getString(1), account).orElseThrow();
      long[] totals = new long[2];
      var rows = tx.query("SELECT l.id, e.id, e.number, e.journal, e.day, e.piece, CASE WHEN l.label = '' THEN e.label ELSE l.label END, l.debit, l.credit, l.letter FROM line l JOIN entry e ON e.id = l.entry_id WHERE l.account_id = ? AND e.year_id = ? AND (e.status = 'POSTED' OR ?) ORDER BY e.day, e.number NULLS LAST, e.id, l.position", r -> {
        totals[0] += r.getLong(8);
        totals[1] += r.getLong(9);
        return new Row(r.getLong(1), r.getLong(2), r.getObject(3, Integer.class), r.getString(4), r.getObject(5, LocalDate.class), r.getString(6), r.getString(7), r.getLong(8), r.getLong(9), r.getString(10), totals[0] - totals[1]);
      }, account, year, drafts);
      var open = rows.stream().filter(r -> r.number != null && r.letter == null).map(r -> new Matcher.Item(r.id, r.day, r.debit - r.credit, r.piece.equals("AN") ? "" : r.piece)).toList();
      return new Detail(number, name, rows, totals[0], totals[1], lettered(number) && open.size() <= 2_000 ? Matcher.letter(open) : List.of());
    });
  }

  /** Lettre plusieurs groupes d'un coup : tous, ou aucun. */
  public void letter(long book, long user, long year, String number, List<List<Long>> groups) {
    db.tx(tx -> {
      Books.require(tx, book, user, Role.EDITOR);
      Books.lockYear(tx, book, year, false);
      if (!lettered(number)) throw ApiException.invalid("Seuls les comptes de tiers (classe 4) se lettrent.");
      long account = lockAccount(tx, book, number);
      var last = tx.one("SELECT max(l.letter) FROM line l JOIN entry e ON e.id = l.entry_id WHERE l.account_id = ? AND e.year_id = ? AND length(l.letter) = (SELECT max(length(m.letter)) FROM line m JOIN entry f ON f.id = m.entry_id WHERE m.account_id = ? AND f.year_id = ?)", r -> r.getString(1) == null ? "" : r.getString(1), account, year, account, year).orElse("");
      var letter = last.isEmpty() ? null : last;
      for (var group : groups) {
        var ids = new ArrayList<>(new java.util.LinkedHashSet<>(group));
        if (ids.size() < 2) throw ApiException.invalid("Choisissez au moins deux lignes.");
        var found = tx.query("SELECT l.debit - l.credit FROM line l JOIN entry e ON e.id = l.entry_id WHERE l.id = ANY (?) AND l.account_id = ? AND e.year_id = ? AND e.status = 'POSTED' AND l.letter IS NULL", r -> r.getLong(1), ids.toArray(Long[]::new), account, year);
        if (found.size() != ids.size()) throw new ApiException(409, "STALE", "Une de ces lignes vient d'être lettrée, ou n'est pas validée. Rechargez la page.");
        long gap = found.stream().mapToLong(Long::longValue).sum();
        if (gap != 0) throw ApiException.invalid("Ces lignes ne se compensent pas : il reste " + Entries.euros(Math.abs(gap)) + ".");
        letter = Letters.after(letter);
        tx.update("UPDATE line SET letter = ?, letter_day = current_date WHERE id = ANY (?)", letter, ids.toArray(Long[]::new));
      }
      return null;
    });
  }

  public void unletter(long book, long user, long year, String number, String letter) {
    db.tx(tx -> {
      Books.require(tx, book, user, Role.EDITOR);
      Books.lockYear(tx, book, year, false);
      return tx.update("UPDATE line l SET letter = NULL, letter_day = NULL FROM entry e WHERE e.id = l.entry_id AND e.year_id = ? AND l.account_id = ? AND l.letter = ?", year, lockAccount(tx, book, number), letter);
    });
  }

  private static long lockAccount(Db.Tx tx, long book, String number) throws SQLException {
    return tx.one("SELECT id FROM ledger_account WHERE book_id = ? AND number = ? FOR UPDATE", r -> r.getLong(1), book, number).orElseThrow(ApiException::notFound);
  }
}
