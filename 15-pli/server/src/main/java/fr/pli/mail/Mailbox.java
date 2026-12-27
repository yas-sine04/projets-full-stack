package fr.pli.mail;

import fr.pli.Db;
import fr.pli.imap.Shape;
import fr.pli.mime.Address;
import fr.pli.mime.Message;
import java.io.ByteArrayOutputStream;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.TreeSet;

/** Les boîtes aux lettres : tout ce qui range, déplace, marque ou supprime passe par ici, pour IMAP comme pour le webmail. */
public final class Mailbox {
  public static final String SEEN = "\\Seen", FLAGGED = "\\Flagged", ANSWERED = "\\Answered", DELETED = "\\Deleted", DRAFT = "\\Draft";
  public record Folder(long id, String name, String role, long validity, long next, boolean subscribed) {}
  /** Un message déposé : son numéro interne, et celui que voit IMAP. */
  public record Placed(long id, long uid) {}
  private record Row(long id, long folder, long uid, long content, long thread) {}

  private final Db db;
  public Mailbox(Db db) { this.db = db; }

  public interface Change<T> { T run(Db.Tx tx, long version) throws SQLException; }
  /** Une modification de la boîte. Les autres sessions l'apprennent quand elle est définitive, jamais avant. */
  public <T> T change(long account, Change<T> work) { return db.tx(tx -> change(tx, account, work)); }
  public static <T> T change(Db.Tx tx, long account, Change<T> work) throws SQLException {
    var version = tx.one("UPDATE accounts SET version = version + 1 WHERE id = ? RETURNING version", r -> r.getLong(1), account);
    if (version == null) throw Problem.missing("Ce compte n'existe plus.");
    var out = work.run(tx, version);
    tx.one("SELECT pg_notify('pli', ?)", r -> null, Long.toString(account));
    return out;
  }

  // Dossiers

  private static final Db.Read<Folder> FOLDER = r -> new Folder(r.getLong("id"), r.getString("name"), r.getString("role"), r.getLong("validity"), r.getLong("next"), r.getBoolean("subscribed"));
  public List<Folder> folders(long account) { return db.list("SELECT * FROM folders WHERE account = ? ORDER BY name", FOLDER, account); }
  public Folder folder(long account, long id) { return found(db.one("SELECT * FROM folders WHERE account = ? AND id = ?", FOLDER, account, id)); }
  public static Folder byRole(Db.Tx tx, long account, String role) throws SQLException { return found(tx.one("SELECT * FROM folders WHERE account = ? AND role = ?", FOLDER, account, role)); }
  private static Folder found(Folder f) { if (f == null) throw Problem.missing("Ce dossier n'existe pas."); return f; }

  static void createDefaults(Db.Tx tx, long account) throws SQLException {
    for (var f : new String[][] {{"INBOX", "inbox"}, {"Brouillons", "drafts"}, {"Envoyés", "sent"}, {"Archives", "archive"}, {"Indésirables", "junk"}, {"Corbeille", "trash"}}) tx.run("INSERT INTO folders (account, name, role) VALUES (?, ?, ?)", account, f[0], f[1]);
  }
  public long createFolder(long account, String name) {
    var clean = folderName(name);
    return change(account, (tx, v) -> {
      if (tx.id("SELECT count(*) FROM folders WHERE account = ?", account) >= 500) throw Problem.bad("500 dossiers au plus.");
      if (tx.one("SELECT 1 FROM folders WHERE account = ? AND lower(name) = lower(?)", r -> 1, account, clean) != null) throw new Problem(409, "EXISTS", "Un dossier porte déjà ce nom.");
      // Un dossier recréé sous le même nom ne doit pas être pris pour l'ancien par un logiciel qui l'avait gardé en mémoire.
      return tx.id("INSERT INTO folders (account, name, validity) VALUES (?, ?, greatest(extract(epoch FROM now())::bigint, (SELECT max(validity) + 1 FROM folders WHERE account = ?))) RETURNING id", account, clean, account);
    });
  }
  public void renameFolder(long account, long id, String name) {
    var clean = folderName(name);
    change(account, (tx, v) -> {
      var f = found(tx.one("SELECT * FROM folders WHERE account = ? AND id = ?", FOLDER, account, id));
      if (f.role != null) throw new Problem(409, "FIXED", "Ce dossier ne peut pas être renommé.");
      if (tx.one("SELECT 1 FROM folders WHERE account = ? AND lower(name) = lower(?) AND id <> ?", r -> 1, account, clean, id) != null) throw new Problem(409, "EXISTS", "Un dossier porte déjà ce nom.");
      if (clean.startsWith(f.name + "/")) throw Problem.bad("Un dossier ne peut pas être rangé dans lui-même.");
      tx.run("UPDATE folders SET name = ? || substr(name, length(?) + 1) WHERE account = ? AND (name = ? OR starts_with(name, ?))", clean, f.name, account, f.name, f.name + "/");
      return null;
    });
  }
  public void deleteFolder(long account, long id) {
    change(account, (tx, v) -> {
      var f = found(tx.one("SELECT * FROM folders WHERE account = ? AND id = ?", FOLDER, account, id));
      if (f.role != null) throw new Problem(409, "FIXED", "Ce dossier ne peut pas être supprimé.");
      tx.run("DELETE FROM folders WHERE id = ?", id);
      return null;
    });
  }
  private static String folderName(String name) {
    var n = name == null ? "" : java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFC).strip().replaceAll("^/+|/+$", "");
    if (n.isEmpty() || n.length() > 200 || n.contains("//") || n.chars().anyMatch(c -> Character.isISOControl(c) || c == '*' || c == '%')) throw Problem.bad("Ce nom de dossier ne convient pas.");
    if (n.equalsIgnoreCase("inbox")) throw new Problem(409, "EXISTS", "Un dossier porte déjà ce nom.");
    return n;
  }

  // Messages

  /** Range les octets et tout ce qu'on en tire. Les fins de ligne deviennent celles du courrier (CR LF). */
  public static long store(Db.Tx tx, byte[] raw, String trust) throws SQLException {
    raw = crlf(raw);
    var m = new Message(raw);
    var from = m.from();
    var everyone = new ArrayList<Address>();
    for (var h : List.of("To", "Cc", "Bcc")) everyone.addAll(m.addresses(h));
    String body = cut(m.readable(), 500_000), subject = cut(zero(m.subject()), 2000), people = cut(zero(String.join(", ", everyone.stream().map(Mailbox::label).toList())), 20_000), sender = cut(zero(label(from)), 500);
    var files = String.join(" ", m.attachments.stream().map(p -> p.filename() == null ? "" : p.filename().replaceAll("[._-]", " ")).toList());
    var sent = m.date();
    var instant = sent == null || sent.getYear() < 1970 || sent.getYear() > 2200 ? null : sent.toInstant();
    return tx.id("""
        INSERT INTO contents (raw, head, message_id, refs, subject, from_name, from_address, recipients, sent, sent_day, body, attachments, envelope, structure, trust, words)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?,
          setweight(to_tsvector('courrier', ?), 'A') || setweight(to_tsvector('courrier', ?), 'B') || to_tsvector('courrier', ?)) RETURNING id""",
        raw, m.root.body, zero(m.id()), m.references().stream().map(Mailbox::zero).toArray(String[]::new), subject, from.name() == null || from.name().isBlank() ? null : cut(zero(from.name()), 500), cut(zero(from.email()), 320), people, instant, instant == null ? null : sent.toLocalDate(), body, m.attachments.size(),
        zero(Shape.envelope(m.root)), zero(Shape.structure(m.root, true)), trust, subject + " " + files, (sender + " " + people).replaceAll("[@.<>_-]", " ") + " " + from.email(), body.replaceAll("\\S{200,}", " "));
  }
  private static String label(Address a) { return a.name() == null || a.name().isBlank() ? a.email() : a.name() + " <" + a.email() + ">"; }
  private static String zero(String s) { return s == null ? null : s.replace("\0", ""); }
  private static String cut(String s, int n) { return s.length() <= n ? s : s.substring(0, Character.isHighSurrogate(s.charAt(n - 1)) ? n - 1 : n); }
  static byte[] crlf(byte[] in) {
    int bare = 0;
    for (int i = 0; i < in.length; i++) if (in[i] == '\n' && (i == 0 || in[i - 1] != '\r')) bare++;
    if (bare == 0) return in;
    var out = new ByteArrayOutputStream(in.length + bare);
    for (int i = 0; i < in.length; i++) { if (in[i] == '\n' && (i == 0 || in[i - 1] != '\r')) out.write('\r'); out.write(in[i]); }
    return out.toByteArray();
  }

  public static Placed place(Db.Tx tx, long version, long account, long folder, long content, Collection<String> flags, Instant received) throws SQLException {
    return place(tx, version, account, folder, content, flags, received, thread(tx, account, content));
  }
  private static Placed place(Db.Tx tx, long version, long account, long folder, long content, Collection<String> flags, Instant received, long thread) throws SQLException {
    long uid = uid(tx, folder);
    long id = tx.id("INSERT INTO messages (account, folder, uid, content, thread, flags, received, version) VALUES (?, ?, ?, ?, ?, ?, ?, ?) RETURNING id", account, folder, uid, content, thread, clean(flags), received, version);
    return new Placed(id, uid);
  }
  private static long uid(Db.Tx tx, long folder) throws SQLException { return tx.id("UPDATE folders SET next = next + 1 WHERE id = ? RETURNING next - 1", folder); }
  private static String[] clean(Collection<String> flags) {
    var out = new TreeSet<String>();
    for (var f : flags) if (!f.equalsIgnoreCase("\\Recent")) out.add(switch (f.toLowerCase()) { case "\\seen" -> SEEN; case "\\flagged" -> FLAGGED; case "\\answered" -> ANSWERED; case "\\deleted" -> DELETED; case "\\draft" -> DRAFT; default -> f; });
    return out.toArray(String[]::new);
  }

  /** La conversation de ce message : celle d'un message qu'il cite, ou qui le cite. Plusieurs : elles n'en font plus qu'une. */
  private static long thread(Db.Tx tx, long account, long content) throws SQLException {
    var found = tx.list("""
        WITH n AS (SELECT message_id, refs FROM contents WHERE id = ?), near AS (
          SELECT c.id FROM n JOIN contents c ON c.message_id = ANY (n.refs || n.message_id)
          UNION SELECT c.id FROM n JOIN contents c ON c.refs @> ARRAY[n.message_id])
        SELECT DISTINCT m.thread FROM near JOIN messages m ON m.content = near.id AND m.account = ? ORDER BY 1""", r -> r.getLong(1), content, account);
    if (found.isEmpty()) return tx.id("SELECT nextval('threads')");
    if (found.size() > 1) tx.run("UPDATE messages SET thread = ? WHERE account = ? AND thread = ANY (?)", found.getFirst(), account, found.subList(1, found.size()).toArray(Long[]::new));
    return found.getFirst();
  }

  private static final Db.Read<Row> ROW = r -> new Row(r.getLong("id"), r.getLong("folder"), r.getLong("uid"), r.getLong("content"), r.getLong("thread"));

  /** Déplace. Rend, dans l'ordre, l'ancien et le nouveau numéro IMAP de chacun. */
  public static List<long[]> move(Db.Tx tx, long version, long account, List<Long> ids, long to) throws SQLException {
    var rows = tx.list("SELECT * FROM messages WHERE account = ? AND id = ANY (?) ORDER BY folder, uid", ROW, account, ids.toArray(Long[]::new));
    var out = new ArrayList<long[]>();
    for (var m : rows) {
      if (m.folder == to) continue;
      long uid = uid(tx, to);
      gone(tx, version, m);
      tx.run("UPDATE messages SET folder = ?, uid = ?, version = ?, filed = now(), flags = array_remove(flags, '\\Deleted') WHERE id = ?", to, uid, version, m.id);
      out.add(new long[] {m.uid, uid});
    }
    return out;
  }
  public static List<long[]> copy(Db.Tx tx, long version, long account, List<Long> ids, long to) throws SQLException {
    var out = new ArrayList<long[]>();
    for (var m : tx.list("SELECT * FROM messages WHERE account = ? AND id = ANY (?) ORDER BY folder, uid", ROW, account, ids.toArray(Long[]::new))) {
      long uid = uid(tx, to);
      tx.run("INSERT INTO messages (account, folder, uid, content, thread, flags, received, version) SELECT account, ?, ?, content, thread, flags, received, ? FROM messages WHERE id = ?", to, uid, version, m.id);
      out.add(new long[] {m.uid, uid});
    }
    return out;
  }
  private static void gone(Db.Tx tx, long version, Row m) throws SQLException { tx.run("INSERT INTO removed (folder, uid, version) VALUES (?, ?, ?)", m.folder, m.uid, version); }

  /** Supprime pour de bon. Le contenu part avec sa dernière copie. */
  public static void delete(Db.Tx tx, long version, long account, List<Long> ids) throws SQLException {
    for (var m : tx.list("DELETE FROM messages WHERE account = ? AND id = ANY (?) RETURNING *", ROW, account, ids.toArray(Long[]::new))) gone(tx, version, m);
  }

  public static void flag(Db.Tx tx, long version, long account, List<Long> ids, Collection<String> add, Collection<String> remove) throws SQLException {
    tx.run("""
        UPDATE messages m SET version = ?, flags = n.flags FROM (
          SELECT id, ARRAY(SELECT DISTINCT f FROM unnest(flags || ?) f WHERE NOT f = ANY (?) ORDER BY f) AS flags FROM messages WHERE account = ? AND id = ANY (?)) n
        WHERE m.id = n.id AND m.flags <> n.flags""", version, clean(add), clean(remove), account, ids.toArray(Long[]::new));
  }
  public static void setFlags(Db.Tx tx, long version, long account, List<Long> ids, Collection<String> flags) throws SQLException {
    var f = clean(flags);
    tx.run("UPDATE messages SET version = ?, flags = ? WHERE account = ? AND id = ANY (?) AND flags <> ?", version, f, account, ids.toArray(Long[]::new), f);
  }

  /** Efface les contenus que plus personne ne garde, et ce qui ne sert qu'un temps. */
  public void tidy(Instant now) {
    db.run("DELETE FROM contents c WHERE NOT EXISTS (SELECT 1 FROM messages WHERE content = c.id) AND NOT EXISTS (SELECT 1 FROM outbox WHERE content = c.id)");
    db.run("DELETE FROM uploads WHERE created < ?", now.minusSeconds(86_400));
    db.run("DELETE FROM sessions WHERE expires < ?", now);
    db.run("DELETE FROM sent_log WHERE at < ?", now.minusSeconds(86_400));
    db.run("DELETE FROM away_replies WHERE at < ?", now.minusSeconds(30 * 86_400));
    // Une session IMAP ne reste jamais aussi longtemps sans se mettre à jour.
    db.run("DELETE FROM removed WHERE at < ?", now.minusSeconds(7 * 86_400));
    // La corbeille et les indésirables se vident seuls au bout de trente jours.
    for (var a : db.list("SELECT m.account, array_agg(m.id) AS ids FROM messages m JOIN folders f ON f.id = m.folder WHERE f.role IN ('junk', 'trash') AND m.filed < ? GROUP BY 1", r -> new Object[] {r.getLong(1), List.of((Long[]) r.getArray(2).getArray())}, now.minusSeconds(30 * 86_400))) {
      @SuppressWarnings("unchecked") var ids = (List<Long>) a[1];
      change((long) a[0], (tx, v) -> { delete(tx, v, (long) a[0], ids); return null; });
    }
  }
}
