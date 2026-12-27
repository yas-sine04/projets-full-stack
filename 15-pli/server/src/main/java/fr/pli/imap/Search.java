package fr.pli.imap;

import fr.pli.Db;
import fr.pli.imap.Command.Bad;
import fr.pli.imap.Command.Numbers;
import fr.pli.imap.Command.Word;
import fr.pli.mail.Mailbox;
import fr.pli.mime.Headers;
import fr.pli.mime.Words;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** La recherche d'IMAP : des critères combinés, évalués message par message. */
final class Search {
  /** Un message candidat. Les colonnes chères ne sont lues que si un critère s'en sert. */
  static final class Candidate {
    long number, uid;
    List<String> flags;
    LocalDate received, sent;
    long size;
    String body;
    byte[] head;
    private Headers headers;
    Headers headers() { if (headers == null) headers = new Headers(head, 0, head.length); return headers; }
  }
  private interface Test { boolean on(Candidate c); }
  private static final Map<String, Integer> MONTHS = new HashMap<>();
  static { var m = List.of("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec"); for (int i = 0; i < 12; i++) MONTHS.put(m.get(i), i + 1); }

  private final long lastNumber, lastUid;
  private boolean row, text, head;
  private final Test test;
  private int count;

  Search(List<Object> keys, long lastNumber, long lastUid) {
    this.lastNumber = lastNumber;
    this.lastUid = lastUid;
    if (keys.isEmpty()) throw new Bad("Il manque un critère");
    test = all(new ArrayList<>(keys));
  }

  private Test all(List<Object> keys) {
    var tests = new ArrayList<Test>();
    while (!keys.isEmpty()) tests.add(one(keys));
    return c -> { for (var t : tests) if (!t.on(c)) return false; return true; };
  }
  private static String next(List<Object> keys) { if (!keys.isEmpty() && keys.removeFirst() instanceof Word w) return w.text(); throw new Bad("Critère incomplet"); }
  private static String words(List<Object> keys) { return Command.utf8(next(keys)).toLowerCase(Locale.ROOT); }

  private Test one(List<Object> keys) {
    if (++count > 500 || keys.isEmpty()) throw new Bad("Critères incomplets ou trop nombreux");
    var first = keys.removeFirst();
    if (first instanceof List<?> l) return all(new ArrayList<>(l));
    var key = ((Word) first).text().toUpperCase(Locale.ROOT);
    switch (key) {
      case "ALL", "OLD": return c -> true;
      case "NEW", "RECENT": return c -> false;
      case "SEEN": return flag(Mailbox.SEEN, true);
      case "UNSEEN": return flag(Mailbox.SEEN, false);
      case "FLAGGED": return flag(Mailbox.FLAGGED, true);
      case "UNFLAGGED": return flag(Mailbox.FLAGGED, false);
      case "ANSWERED": return flag(Mailbox.ANSWERED, true);
      case "UNANSWERED": return flag(Mailbox.ANSWERED, false);
      case "DELETED": return flag(Mailbox.DELETED, true);
      case "UNDELETED": return flag(Mailbox.DELETED, false);
      case "DRAFT": return flag(Mailbox.DRAFT, true);
      case "UNDRAFT": return flag(Mailbox.DRAFT, false);
      case "KEYWORD": return flag(next(keys), true);
      case "UNKEYWORD": return flag(next(keys), false);
      case "NOT": { var t = one(keys); return c -> !t.on(c); }
      case "OR": { Test a = one(keys), b = one(keys); return c -> a.on(c) || b.on(c); }
      case "UID": { var n = Numbers.parse(next(keys), lastUid); return c -> n.has(c.uid); }
      case "LARGER": { long n = size(keys); row = true; return c -> c.size > n; }
      case "SMALLER": { long n = size(keys); row = true; return c -> c.size < n; }
      case "SINCE": { var d = date(keys); return c -> !c.received.isBefore(d); }
      case "BEFORE": { var d = date(keys); return c -> c.received.isBefore(d); }
      case "ON": { var d = date(keys); return c -> c.received.equals(d); }
      case "SENTSINCE": { var d = date(keys); return c -> c.sent != null && !c.sent.isBefore(d); }
      case "SENTBEFORE": { var d = date(keys); return c -> c.sent != null && c.sent.isBefore(d); }
      case "SENTON": { var d = date(keys); return c -> d.equals(c.sent); }
      case "FROM", "TO", "CC", "BCC", "SUBJECT": { var w = words(keys); return header(key, w); }
      case "HEADER": { var name = next(keys); return header(name, words(keys)); }
      case "BODY": { var w = words(keys); row = text = true; return c -> c.body.toLowerCase(Locale.ROOT).contains(w); }
      case "TEXT": {
        var w = words(keys);
        row = text = head = true;
        return c -> c.body.toLowerCase(Locale.ROOT).contains(w) || c.headers().fields.stream().anyMatch(f -> (f.name() + ": " + decoded(c.headers().latin(f))).toLowerCase(Locale.ROOT).contains(w));
      }
      default: {
        if (!Character.isDigit(key.charAt(0)) && key.charAt(0) != '*') throw new Bad("Critère inconnu : " + key);
        var n = Numbers.parse(key, lastNumber);
        return c -> n.has(c.number);
      }
    }
  }
  private static Test flag(String f, boolean wanted) { return c -> c.flags.stream().anyMatch(f::equalsIgnoreCase) == wanted; }
  private Test header(String name, String w) {
    row = head = true;
    return c -> c.headers().fields.stream().anyMatch(f -> f.name().equalsIgnoreCase(name) && decoded(c.headers().latin(f)).toLowerCase(Locale.ROOT).contains(w));
  }
  private static String decoded(String latin) { return Words.decode(Command.utf8(latin)); }
  private static long size(List<Object> keys) { try { return Long.parseLong(next(keys)); } catch (NumberFormatException e) { throw new Bad("Il faut un nombre"); } }
  private LocalDate date(List<Object> keys) {
    row = true;
    var p = next(keys).toLowerCase(Locale.ROOT).split("-");
    try { return LocalDate.of(Integer.parseInt(p[2]), MONTHS.get(p[1]), Integer.parseInt(p[0])); } catch (RuntimeException e) { throw new Bad("Date mal écrite"); }
  }

  /** Les messages retenus parmi ceux que la session connaît. */
  List<Candidate> run(Db db, long folder, List<Candidate> known) {
    if (!row) return known.stream().filter(test::on).toList();
    var byUid = new HashMap<Long, Candidate>();
    for (var c : known) byUid.put(c.uid, c);
    var out = new ArrayList<Candidate>();
    db.tx(tx -> {
      tx.each("SELECT m.uid, m.received, c.sent_day, length(c.raw) AS size" + (text ? ", c.body" : "") + (head ? ", substring(c.raw FROM 1 FOR c.head) AS head" : "") + " FROM messages m JOIN contents c ON c.id = m.content WHERE m.folder = ? ORDER BY m.uid", r -> {
        var c = byUid.get(r.getLong("uid"));
        if (c == null) return null;
        fill(c, r);
        if (test.on(c)) out.add(c);
        c.body = null;
        c.head = null;
        c.headers = null;
        return null;
      }, folder);
      return null;
    });
    return out;
  }
  private void fill(Candidate c, java.sql.ResultSet r) throws SQLException {
    c.received = Db.instant(r, "received").atOffset(ZoneOffset.UTC).toLocalDate();
    c.sent = r.getObject("sent_day", LocalDate.class);
    c.size = r.getLong("size");
    if (text) c.body = r.getString("body");
    if (head) c.head = r.getBytes("head");
  }
}
