package fr.folio.store;

import fr.folio.bank.Matcher;
import fr.folio.bank.StatementException;
import fr.folio.bank.StatementReader;
import fr.folio.books.Chart;
import fr.folio.core.ApiException;
import fr.folio.core.Db;
import jakarta.inject.Singleton;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Relevés bancaires et rapprochement avec les écritures. Le rapprochement ne tient pas compte des exercices. */
@Singleton
public class Banking {
  private static final int SHOWN = 100;
  private static final int CONSIDERED = 1_000;

  public record BankLine(long id, LocalDate day, String label, long amount) {}

  /** Mouvement du compte 512 qui n'est sur aucun relevé. */
  public record LedgerLine(long id, long entryId, int number, LocalDate day, String piece, String label, long amount) {}

  /** proposal : écritures qui pourraient correspondre. account : compte habituel des opérations semblables. */
  public record Waiting(BankLine line, List<LedgerLine> proposal, boolean sure, String account) {}

  public record Matched(BankLine line, List<LedgerLine> entries) {}

  /** expected : ce que la banque devrait afficher, déduit des écritures. announced : ce que dit le dernier relevé. */
  public record State(long ledger, long onlyLedger, long onlyBank, long expected, Long announced, LocalDate announcedDay, List<Waiting> waiting, int waitingTotal, List<LedgerLine> missing, int missingTotal, List<Matched> matched, int sure) {}

  public record Imported(int added, int known) {}

  private final Db db;

  public Banking(Db db) {
    this.db = db;
  }

  private static long bankAccount(Db.Tx tx, long book, String number, boolean lock) throws SQLException {
    if (!number.startsWith("51")) throw ApiException.invalid("Choisissez un compte de banque, dont le numéro commence par 51.");
    return tx.one("SELECT id FROM ledger_account WHERE book_id = ? AND number = ?" + (lock ? " FOR UPDATE" : ""), r -> r.getLong(1), book, number).orElseThrow(ApiException::notFound);
  }

  public Imported load(long book, long user, String number, byte[] file) {
    fr.folio.bank.Statement statement;
    try {
      statement = StatementReader.read(file);
    } catch (StatementException e) {
      throw ApiException.invalid(e.getMessage());
    }
    return db.tx(tx -> {
      Books.require(tx, book, user, Role.EDITOR);
      long account = bankAccount(tx, book, number, true);
      var rows = statement.rows();
      int added = tx.update("INSERT INTO bank_line (book_id, account_id, day, label, amount, external_id) SELECT ?, ?, * FROM unnest(?::date[], ?::text[], ?::bigint[], ?::text[]) ON CONFLICT DO NOTHING", book, account,
          rows.stream().map(r -> r.day().toString()).toArray(String[]::new), rows.stream().map(fr.folio.bank.Statement.Row::label).toArray(String[]::new), rows.stream().map(fr.folio.bank.Statement.Row::amount).toArray(Long[]::new), rows.stream().map(fr.folio.bank.Statement.Row::id).toArray(String[]::new));
      if (statement.balance() != null) tx.update("INSERT INTO bank_balance VALUES (?, ?, ?) ON CONFLICT (account_id) DO UPDATE SET day = excluded.day, amount = excluded.amount WHERE excluded.day >= bank_balance.day", account, statement.balanceDay(), statement.balance());
      return new Imported(added, rows.size() - added);
    });
  }

  private record Announced(LocalDate day, long amount) {}

  public State state(long book, long user, String number) {
    return db.tx(tx -> {
      Books.require(tx, book, user, Role.READER);
      long account = bankAccount(tx, book, number, false);
      // Les reports de clôture répètent des mouvements déjà comptés ; un solde de départ saisi à la main, lui, compte.
      long ledger = tx.one("SELECT coalesce(sum(l.debit - l.credit), 0)::bigint FROM line l JOIN entry e ON e.id = l.entry_id WHERE l.account_id = ? AND e.status = 'POSTED' AND NOT e.opening", r -> r.getLong(1), account).orElseThrow();
      var missing = missing(tx, account);
      var bank = waiting(tx, account);
      long onlyLedger = missing.stream().mapToLong(LedgerLine::amount).sum();
      long onlyBank = bank.stream().mapToLong(BankLine::amount).sum();
      var announced = tx.one("SELECT day, amount FROM bank_balance WHERE account_id = ?", r -> new Announced(r.getObject(1, LocalDate.class), r.getLong(2)), account);
      var proposals = new HashMap<Long, Matcher.Proposal>();
      for (var p : propose(bank, missing)) proposals.put(p.bank(), p);
      var lines = new HashMap<Long, LedgerLine>();
      for (var l : missing) lines.put(l.id, l);
      var habits = habits(tx, account);
      var waiting = bank.stream().limit(SHOWN).map(b -> {
        var p = proposals.get(b.id);
        return new Waiting(b, p == null ? List.of() : p.lines().stream().map(lines::get).toList(), p != null && p.sure(), p != null ? null : Matcher.closest(b.label, habits));
      }).toList();
      var a = announced.orElse(null);
      return new State(ledger, onlyLedger, onlyBank, ledger - onlyLedger + onlyBank, a == null ? null : a.amount, a == null ? null : a.day, waiting, bank.size(), missing.stream().limit(SHOWN).toList(), missing.size(), matched(tx, account),
          (int) proposals.values().stream().filter(Matcher.Proposal::sure).count());
    });
  }

  private static List<Matcher.Proposal> propose(List<BankLine> bank, List<LedgerLine> missing) {
    return Matcher.propose(bank.stream().limit(CONSIDERED).map(b -> new Matcher.Item(b.id, b.day, b.amount, b.label)).toList(), missing.stream().limit(CONSIDERED).map(l -> new Matcher.Item(l.id, l.day, l.amount, l.piece + " " + l.label)).toList());
  }

  private static List<BankLine> waiting(Db.Tx tx, long account) throws SQLException {
    return tx.query("SELECT b.id, b.day, b.label, b.amount FROM bank_line b WHERE b.account_id = ? AND NOT EXISTS (SELECT 1 FROM bank_match m WHERE m.bank_line_id = b.id) ORDER BY b.day, b.id", r -> new BankLine(r.getLong(1), r.getObject(2, LocalDate.class), r.getString(3), r.getLong(4)), account);
  }

  private static final String LEDGER = "SELECT l.id, e.id, e.number, e.day, e.piece, CASE WHEN l.label = '' THEN e.label ELSE l.label END, l.debit - l.credit FROM line l JOIN entry e ON e.id = l.entry_id";

  private static LedgerLine ledgerLine(java.sql.ResultSet r) throws SQLException {
    return new LedgerLine(r.getLong(1), r.getLong(2), r.getInt(3), r.getObject(4, LocalDate.class), r.getString(5), r.getString(6), r.getLong(7));
  }

  /** Une écriture et son annulation se compensent : la banque n'en verra aucune. */
  private static List<LedgerLine> missing(Db.Tx tx, long account) throws SQLException {
    return tx.query(LEDGER + " WHERE l.account_id = ? AND e.status = 'POSTED' AND e.journal <> '" + Chart.OPENING_JOURNAL + "' AND NOT EXISTS (SELECT 1 FROM bank_match m WHERE m.line_id = l.id) AND NOT " + CANCELLED + " ORDER BY e.day, l.id", Banking::ledgerLine, account);
  }

  /** Annulation d'une écriture qui n'était pas pointée, ou écriture ainsi annulée. */
  private static final String CANCELLED = """
      (EXISTS (SELECT 1 FROM entry x WHERE x.reverses = e.id AND NOT EXISTS (SELECT 1 FROM line k JOIN bank_match m ON m.line_id = k.id WHERE k.entry_id = x.id))
       OR e.reverses IS NOT NULL AND NOT EXISTS (SELECT 1 FROM line k JOIN bank_match m ON m.line_id = k.id WHERE k.entry_id = e.reverses))""";

  private static List<Matched> matched(Db.Tx tx, long account) throws SQLException {
    var found = new LinkedHashMap<Long, Matched>();
    for (var b : tx.query("SELECT b.id, b.day, b.label, b.amount FROM bank_line b WHERE b.account_id = ? AND EXISTS (SELECT 1 FROM bank_match m WHERE m.bank_line_id = b.id) ORDER BY b.day DESC, b.id DESC LIMIT 30", r -> new BankLine(r.getLong(1), r.getObject(2, LocalDate.class), r.getString(3), r.getLong(4)), account)) found.put(b.id, new Matched(b, new ArrayList<>()));
    tx.query("SELECT x.*, m.bank_line_id FROM bank_match m JOIN LATERAL (" + LEDGER + " WHERE l.id = m.line_id) x ON true WHERE m.bank_line_id = ANY (?) ORDER BY m.line_id", r -> found.get(r.getLong(8)).entries.add(ledgerLine(r)), (Object) found.keySet().toArray(Long[]::new));
    return List.copyOf(found.values());
  }

  /** Libellés de relevé déjà traités, et le compte de contrepartie choisi alors. */
  private static Map<String, String> habits(Db.Tx tx, long account) throws SQLException {
    var past = new LinkedHashMap<String, String>();
    // La contrepartie est la plus grosse des autres lignes ; la TVA, plus petite, ne la cache pas.
    tx.query("SELECT DISTINCT ON (b.id) b.id, b.label, a.number FROM bank_line b JOIN bank_match m ON m.bank_line_id = b.id JOIN line l ON l.id = m.line_id JOIN line o ON o.entry_id = l.entry_id AND o.account_id <> l.account_id JOIN ledger_account a ON a.id = o.account_id WHERE b.account_id = ? ORDER BY b.id DESC, o.debit + o.credit DESC LIMIT 500", r -> past.putIfAbsent(r.getString(2), r.getString(3)), account);
    return past;
  }

  /** Pointe une ligne de relevé avec une ou plusieurs écritures de même total. */
  public void match(long book, long user, String number, long bankLine, List<Long> lines) {
    db.tx(tx -> {
      Books.require(tx, book, user, Role.EDITOR);
      match(tx, bankAccount(tx, book, number, true), bankLine, lines);
      return null;
    });
  }

  /** Le compte doit être verrouillé : deux personnes ne pointent pas la même ligne. */
  private static void match(Db.Tx tx, long account, long bankLine, List<Long> lines) throws SQLException {
    long amount = tx.one("SELECT amount FROM bank_line b WHERE id = ? AND account_id = ?", r -> r.getLong(1), bankLine, account).orElseThrow(ApiException::notFound);
    var ids = lines.stream().distinct().toArray(Long[]::new);
    if (tx.one("SELECT 1 FROM bank_match WHERE bank_line_id = ? OR line_id = ANY (?)", r -> r.getInt(1), bankLine, ids).isPresent()) throw new ApiException(409, "STALE", "Déjà rapproché. Rechargez la page.");
    var amounts = tx.query("SELECT l.debit - l.credit FROM line l JOIN entry e ON e.id = l.entry_id WHERE l.id = ANY (?) AND l.account_id = ? AND e.status = 'POSTED' AND e.journal <> '" + Chart.OPENING_JOURNAL + "'", r -> r.getLong(1), ids, account);
    if (amounts.isEmpty() || amounts.size() != ids.length) throw ApiException.notFound();
    long gap = amount - amounts.stream().mapToLong(Long::longValue).sum();
    if (gap != 0) throw ApiException.invalid("Les montants diffèrent de " + Entries.euros(Math.abs(gap)) + ".");
    for (long id : ids) tx.update("INSERT INTO bank_match VALUES (?, ?)", id, bankLine);
  }

  /** Accepte toutes les propositions sans ambiguïté. */
  public int matchSure(long book, long user, String number) {
    return db.tx(tx -> {
      Books.require(tx, book, user, Role.EDITOR);
      long account = bankAccount(tx, book, number, true);
      int count = 0;
      for (var p : propose(waiting(tx, account), missing(tx, account))) {
        if (!p.sure()) continue;
        match(tx, account, p.bank(), p.lines());
        count++;
      }
      return count;
    });
  }

  public void unmatch(long book, long user, String number, long bankLine) {
    db.tx(tx -> {
      Books.require(tx, book, user, Role.EDITOR);
      return tx.update("DELETE FROM bank_match m USING bank_line b WHERE b.id = m.bank_line_id AND b.id = ? AND b.account_id = ?", bankLine, bankAccount(tx, book, number, true));
    });
  }

  /** Enregistre, valide et pointe d'un coup l'écriture d'une opération vue sur le relevé. */
  public Entries.Entry record(long book, long user, String number, long bankLine, Entries.Draft draft) {
    return db.tx(tx -> {
      Books.require(tx, book, user, Role.EDITOR);
      long account = bankAccount(tx, book, number, true);
      if (draft.day() == null) throw ApiException.invalid("Indiquez la date.");
      var year = Books.lockYear(tx, book, Books.yearOf(tx, book, draft.day()), true);
      long id = Entries.insert(tx, book, user, draft);
      Entries.post(tx, year, List.of(id));
      match(tx, account, bankLine, tx.query("SELECT id FROM line WHERE entry_id = ? AND account_id = ?", r -> r.getLong(1), id, account));
      return Entries.load(tx, book, id);
    });
  }
}
