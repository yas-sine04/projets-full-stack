package fr.folio.store;

import fr.folio.books.Chain;
import fr.folio.books.Chart;
import fr.folio.books.Fec;
import fr.folio.books.Statements;
import fr.folio.core.ApiException;
import fr.folio.core.Db;
import jakarta.inject.Singleton;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;

/** Ce qui porte sur un exercice entier : états, contrôle, export et clôture. */
@Singleton
public class Years {
  private static final ZoneId PARIS = ZoneId.of("Europe/Paris");

  public record Reports(Statements.Report report, List<Statements.Total> totals) {}

  /** broken : numéro de la première écriture qui ne correspond plus à son empreinte, null si tout va bien. */
  public record Check(int checked, Integer broken, String fingerprint) {}

  public record Export(String fileName, byte[] content) {}

  private final Db db;
  private final Books books;

  public Years(Db db, Books books) {
    this.db = db;
    this.books = books;
  }

  static void requireYear(Db.Tx tx, long book, long year) throws SQLException {
    tx.one("SELECT 1 FROM fiscal_year WHERE id = ? AND book_id = ?", r -> r.getInt(1), year, book).orElseThrow(ApiException::notFound);
  }

  public Reports reports(long book, long user, long year, boolean drafts) {
    return db.tx(tx -> {
      Books.require(tx, book, user, Role.READER);
      requireYear(tx, book, year);
      var totals = totals(tx, year, drafts);
      return new Reports(Statements.report(totals), totals);
    });
  }

  static List<Statements.Total> totals(Db.Tx tx, long year, boolean drafts) throws SQLException {
    return tx.query("SELECT a.id, a.number, a.name, sum(l.debit)::bigint, sum(l.credit)::bigint FROM entry e JOIN line l ON l.entry_id = e.id JOIN ledger_account a ON a.id = l.account_id WHERE e.year_id = ? AND (e.status = 'POSTED' OR ?) GROUP BY a.id ORDER BY a.number",
        r -> new Statements.Total(r.getLong(1), r.getString(2), r.getString(3), r.getLong(4), r.getLong(5)), year, drafts);
  }

  /** Recalcule toutes les empreintes depuis le contenu enregistré. */
  public Check verify(long book, long user, long year) {
    record Stored(byte[] hash, Chain.Entry entry) {}
    record Last(int number, byte[] hash) {}
    return db.tx(tx -> {
      Books.require(tx, book, user, Role.READER);
      var last = tx.one("SELECT last_number, last_hash FROM fiscal_year WHERE id = ? AND book_id = ? FOR SHARE", r -> new Last(r.getInt(1), r.getBytes(2)), year, book).orElseThrow(ApiException::notFound);
      var stored = new ArrayList<Stored>();
      tx.query("SELECT e.*, l.label AS line_label, l.debit, l.credit, a.number AS account FROM entry e LEFT JOIN line l ON l.entry_id = e.id LEFT JOIN ledger_account a ON a.id = l.account_id WHERE e.year_id = ? AND e.status = 'POSTED' ORDER BY e.number, l.position", r -> {
        int number = r.getInt("number");
        if (stored.isEmpty() || stored.getLast().entry.number() != number) {
          stored.add(new Stored(r.getBytes("hash"), new Chain.Entry(number, r.getString("journal"), r.getObject("day", LocalDate.class), r.getString("piece"), r.getString("label"), r.getObject("posted_at", OffsetDateTime.class).toInstant(), r.getObject("reverses", Long.class), r.getBoolean("opening"), new ArrayList<>())));
        }
        if (r.getString("account") != null) stored.getLast().entry.lines().add(new Chain.Line(r.getString("account"), r.getString("line_label"), r.getLong("debit"), r.getLong("credit")));
        return null;
      }, year);
      var hash = Chain.start();
      int number = 0;
      for (var s : stored) {
        hash = Chain.next(hash, s.entry);
        if (s.entry.number() != ++number || !Arrays.equals(hash, s.hash)) return new Check(number - 1, number, null);
      }
      // Les dernières écritures ont pu être retirées.
      if (number != last.number || !Arrays.equals(hash, last.hash)) return new Check(number, number + 1, null);
      return new Check(number, null, HexFormat.of().formatHex(hash));
    });
  }

  public Export fec(long book, long user, long year) {
    return db.tx(tx -> {
      Books.require(tx, book, user, Role.READER);
      requireYear(tx, book, year);
      var siren = books.siren(tx, book).orElseThrow(() -> ApiException.invalid("Indiquez d'abord le numéro SIREN dans les réglages : il fait partie du nom du fichier."));
      var ends = tx.one("SELECT ends FROM fiscal_year WHERE id = ?", r -> r.getObject(1, LocalDate.class), year).orElseThrow();
      var rows = tx.query("""
          SELECT e.journal, j.name, e.number, e.day, a.number, a.name, e.piece, CASE WHEN l.label = '' THEN e.label ELSE l.label END, l.debit, l.credit, l.letter, l.letter_day, e.posted_at
          FROM entry e JOIN journal j ON j.book_id = e.book_id AND j.code = e.journal JOIN line l ON l.entry_id = e.id JOIN ledger_account a ON a.id = l.account_id
          WHERE e.year_id = ? AND e.status = 'POSTED' ORDER BY e.number, l.position""",
          r -> new Fec.Row(r.getString(1), r.getString(2), r.getInt(3), r.getObject(4, LocalDate.class), r.getString(5), r.getString(6), r.getString(7).isEmpty() ? "NC" : r.getString(7), r.getString(8), r.getLong(9), r.getLong(10), r.getString(11), r.getObject(12, LocalDate.class),
              r.getObject(13, OffsetDateTime.class).atZoneSameInstant(PARIS).toLocalDate()), year);
      return new Export(siren + "FEC" + ends.toString().replace("-", "") + ".txt", Fec.write(rows));
    });
  }

  /**
   * Clôt l'exercice et reporte les soldes des comptes de bilan dans le suivant. Les factures et règlements de tiers qui
   * ne sont pas lettrés sont reportés un par un, pour pouvoir l'être plus tard.
   */
  public void close(long book, long user, long year) {
    db.tx(tx -> {
      Books.require(tx, book, user, Role.OWNER);
      var current = Books.lockYear(tx, book, year, true);
      if (tx.one("SELECT 1 FROM fiscal_year WHERE book_id = ? AND starts < ? AND closed_at IS NULL", r -> r.getInt(1), book, current.starts()).isPresent()) throw new ApiException(409, "ORDER", "Clôturez d'abord l'exercice précédent.");
      int drafts = tx.one("SELECT count(*) FROM entry WHERE year_id = ? AND status = 'DRAFT'", r -> r.getInt(1), year).orElseThrow();
      if (drafts > 0) throw new ApiException(409, "DRAFTS", drafts == 1 ? "Il reste un brouillon dans cet exercice : validez-le ou supprimez-le." : "Il reste " + drafts + " brouillons dans cet exercice : validez-les ou supprimez-les.");
      var following = tx.one("SELECT id FROM fiscal_year WHERE book_id = ? AND starts > ? ORDER BY starts LIMIT 1", r -> r.getLong(1), book, current.ends());
      var next = Books.lockYear(tx, book, following.isPresent() ? following.get() : Books.nextYear(tx, book), true);
      var lines = opening(tx, book, year);
      tx.update("UPDATE fiscal_year SET closed_at = now() WHERE id = ?", year);
      if (lines.isEmpty()) return null;
      long id = tx.one("INSERT INTO entry (book_id, year_id, journal, day, piece, label, created_by, opening) VALUES (?, ?, ?, ?, 'AN', ?, ?, true) RETURNING id", r -> r.getLong(1), book, next.id(), Chart.OPENING_JOURNAL, next.starts(), "À-nouveaux au " + String.format("%1$td/%1$tm/%1$tY", next.starts()), user).orElseThrow();
      int position = 0;
      for (var l : lines) tx.update("INSERT INTO line (book_id, entry_id, position, account_id, label, debit, credit) VALUES (?, ?, ?, ?, ?, ?, ?)", book, id, ++position, l.account, l.label, Math.max(0, l.amount), Math.max(0, -l.amount));
      return Entries.post(tx, next, List.of(id));
    });
  }

  private record Carried(long account, String label, long amount) {}

  private static List<Carried> opening(Db.Tx tx, long book, long year) throws SQLException {
    var totals = totals(tx, year, false);
    var lines = new ArrayList<Carried>();
    for (var t : totals) {
      if (t.number().charAt(0) >= '6') continue;
      if (t.number().startsWith("40") || t.number().startsWith("41")) {
        // Les lignes lettrées s'annulent : le détail du reste a le même total que le compte.
        lines.addAll(tx.query("SELECT CASE WHEN l.label <> '' THEN l.label WHEN e.piece <> '' AND e.piece <> 'AN' THEN e.piece || ' ' || e.label ELSE e.label END, l.debit - l.credit FROM line l JOIN entry e ON e.id = l.entry_id WHERE e.year_id = ? AND e.status = 'POSTED' AND l.account_id = ? AND l.letter IS NULL ORDER BY e.day, l.id",
            r -> new Carried(t.id(), r.getString(1).length() > 200 ? r.getString(1).substring(0, 200) : r.getString(1), r.getLong(2)), year, t.id()));
      } else if (t.balance() != 0) {
        lines.add(new Carried(t.id(), "", t.balance()));
      }
    }
    long result = Statements.result(totals);
    if (result != 0) {
      var number = result > 0 ? Chart.PROFIT : Chart.LOSS;
      lines.add(new Carried(Books.accountId(tx, book, number), "Résultat de l'exercice précédent", -result));
    }
    return lines;
  }
}
