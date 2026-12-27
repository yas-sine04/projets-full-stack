package fr.pli.imap;

import fr.pli.Db;
import fr.pli.Hub;
import fr.pli.Settings;
import fr.pli.imap.Command.Bad;
import fr.pli.imap.Command.Numbers;
import fr.pli.imap.Command.Word;
import fr.pli.mail.Accounts;
import fr.pli.mail.Mailbox;
import fr.pli.mail.Mailbox.Folder;
import fr.pli.mail.Problem;
import fr.pli.mime.Dates;
import fr.pli.mime.Part;
import fr.pli.smtp.Listener;
import fr.pli.smtp.Tls;
import fr.pli.smtp.Wire;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Semaphore;
import java.util.regex.Pattern;

/** Les boîtes aux lettres pour les logiciels de courrier (IMAP4rev1, RFC 3501). */
public final class ImapServer {
  private static final String BASE = "IMAP4rev1 LITERAL+ ID ENABLE", INSIDE = BASE + " IDLE NAMESPACE UIDPLUS UNSELECT CHILDREN MOVE SPECIAL-USE";
  private static final Map<String, String> USES = Map.of("drafts", "\\Drafts", "sent", "\\Sent", "archive", "\\Archive", "junk", "\\Junk", "trash", "\\Trash");
  private final Settings settings;
  private final Db db;
  private final Mailbox mailbox;
  private final Accounts accounts;
  private final Hub hub;
  private final Tls tls;
  private final Clock clock;

  public ImapServer(Settings settings, Db db, Mailbox mailbox, Accounts accounts, Hub hub, Tls tls, Clock clock) { this.settings = settings; this.db = db; this.mailbox = mailbox; this.accounts = accounts; this.hub = hub; this.tls = tls; this.clock = clock; }

  public Listener open(int port, boolean encrypted) throws IOException {
    return new Listener("imap", port, "* BYE Trop de connexions", w -> { if (encrypted) w.upgrade(tls.server(w.socket())); new Session(w).run(); });
  }

  private static final class Entry {
    final long uid, id;
    List<String> flags;
    Entry(long uid, long id, List<String> flags) { this.uid = uid; this.id = id; this.flags = flags; }
  }

  private final class Session {
    private final Wire wire;
    private Accounts.Account who;
    private Folder folder;
    private boolean readOnly;
    private final ArrayList<Entry> entries = new ArrayList<>();
    /** Jusqu'où les changements, et les départs, ont été annoncés. */
    private long seenChanges, seenGone;
    /** Les marques libres (« $Label1 ») déjà annoncées pour ce dossier. */
    private final TreeSet<String> words = new TreeSet<>();

    Session(Wire wire) { this.wire = wire; }

    private boolean confidential() { return wire.secure() || wire.socket().getInetAddress().isLoopbackAddress(); }
    private String capabilities() { return who != null ? INSIDE : BASE + (wire.secure() ? "" : " STARTTLS") + (confidential() ? " AUTH=PLAIN SASL-IR" : " LOGINDISABLED"); }

    void run() throws IOException {
      wire.say("* OK [CAPABILITY " + capabilities() + "] Pli");
      int errors = 0;
      while (true) {
        var tag = "*";
        try {
          var c = Command.read(wire, settings.maxMessage(), who != null);
          if (c == null) return;
          tag = c.tag;
          if (c.name.equals("LOGOUT")) { wire.write("* BYE Au revoir\r\n").say(tag + " OK Fini"); return; }
          handle(c);
          errors = 0;
        } catch (Bad e) {
          wire.sayText((e.tag != null ? e.tag : tag) + " BAD " + e.getMessage());
          errors++;
        } catch (Problem e) {
          wire.sayText(tag + " NO " + (e.code.equals("WRONG") ? "[AUTHENTICATIONFAILED] " : e.code.equals("EXISTS") ? "[ALREADYEXISTS] " : e.code.equals("FIXED") ? "[CANNOT] " : "") + e.getMessage());
          if (who == null) errors++;
        } catch (Wire.TooLong e) {
          wire.sayText("* BYE Ligne trop longue");
          return;
        } catch (Db.Failure e) {
          org.slf4j.LoggerFactory.getLogger(ImapServer.class).error("Commande interrompue", e);
          wire.sayText(tag + " NO [SERVERBUG] Problème passager, réessayez");
          errors++;
        }
        if (errors >= 10) { wire.sayText("* BYE Trop d'erreurs"); return; }
      }
    }

    private void ok(Command c, String text) throws IOException { wire.say(c.tag + " OK " + text); }

    private void handle(Command c) throws IOException {
      switch (c.name) {
        case "CAPABILITY" -> { wire.write("* CAPABILITY " + capabilities() + "\r\n"); ok(c, "Fini"); }
        case "NOOP", "CHECK" -> { if (folder != null) sync(true, 0); ok(c, "Fini"); }
        case "ID" -> { wire.write("* ID (\"name\" \"Pli\")\r\n"); ok(c, "Fini"); }
        case "STARTTLS" -> {
          if (wire.secure()) throw new Bad("Déjà chiffré");
          wire.nothingPending();
          ok(c, "Allez-y");
          wire.upgrade(tls.server(wire.socket()));
        }
        case "LOGIN" -> signIn(c, c.utf8(), c.utf8());
        case "AUTHENTICATE" -> {
          if (!c.upper().equals("PLAIN")) throw new Problem(400, "BAD", "Méthode inconnue");
          if (!c.more()) wire.say("+ ");
          var given = c.more() ? c.text() : wire.line(4000);
          String[] parts;
          try { parts = new String(Base64.getDecoder().decode(given), StandardCharsets.UTF_8).split("\0", -1); } catch (IllegalArgumentException e) { throw new Bad("Réponse illisible"); }
          if (parts.length != 3) throw new Bad("Réponse illisible");
          signIn(c, parts[1], parts[2]);
        }
        default -> {
          if (who == null) throw new Bad("Identifiez-vous d'abord");
          inside(c);
        }
      }
    }
    private void signIn(Command c, String user, String password) throws IOException {
      if (who != null) throw new Bad("Déjà identifié");
      if (!confidential()) throw new Problem(403, "PRIVACY", "[PRIVACYREQUIRED] Passez d'abord en TLS (STARTTLS)");
      who = accounts.signInApp(user, password, wire.socket().getInetAddress().getHostAddress());
      wire.socket().setSoTimeout(1_860_000);
      ok(c, "[CAPABILITY " + capabilities() + "] Bienvenue");
    }

    private Folder find(String name) {
      for (var f : mailbox.folders(who.id())) if (f.name().equals(name) || f.name().equals("INBOX") && name.equalsIgnoreCase("INBOX")) return f;
      return null;
    }
    private Folder need(String name, String code) { var f = find(name); if (f == null) throw new Problem(404, "MISSING", code + "Ce dossier n'existe pas"); return f; }

    private void inside(Command c) throws IOException {
      switch (c.name) {
        case "ENABLE" -> { wire.write("* ENABLED\r\n"); ok(c, "Fini"); }
        case "NAMESPACE" -> { wire.write("* NAMESPACE ((\"\" \"/\")) NIL NIL\r\n"); ok(c, "Fini"); }
        case "LIST", "LSUB" -> list(c);
        case "SUBSCRIBE", "UNSUBSCRIBE" -> { var f = need(c.folder(), "[NONEXISTENT] "); db.run("UPDATE folders SET subscribed = ? WHERE id = ?", c.name.equals("SUBSCRIBE"), f.id()); ok(c, "Fini"); }
        case "CREATE" -> { mailbox.createFolder(who.id(), c.folder()); ok(c, "Créé"); }
        case "DELETE" -> { mailbox.deleteFolder(who.id(), need(c.folder(), "[NONEXISTENT] ").id()); ok(c, "Supprimé"); }
        case "RENAME" -> { mailbox.renameFolder(who.id(), need(c.folder(), "[NONEXISTENT] ").id(), c.folder()); ok(c, "Renommé"); }
        case "STATUS" -> status(c);
        case "SELECT", "EXAMINE" -> select(c);
        case "APPEND" -> append(c);
        case "IDLE" -> idle(c);
        default -> { if (folder == null) throw new Bad("Commande inconnue, ou aucun dossier ouvert"); opened(c); }
      }
    }

    private void list(Command c) throws IOException {
      String reference = c.folder(), wanted = c.folder();
      c.end();
      if (wanted.isEmpty()) { wire.write("* " + c.name + " (\\Noselect) \"/\" \"\"\r\n"); ok(c, "Fini"); return; }
      var pattern = new StringBuilder();
      for (char x : (reference + wanted).toCharArray()) pattern.append(x == '*' ? ".*" : x == '%' ? "[^/]*" : Pattern.quote(Character.toString(x)));
      var p = Pattern.compile(pattern.toString(), wanted.equalsIgnoreCase("INBOX") ? Pattern.CASE_INSENSITIVE : 0);
      var all = new LinkedHashMap<String, Folder>();
      for (var f : mailbox.folders(who.id())) {
        if (c.name.equals("LSUB") && !f.subscribed()) continue;
        // « clients/dupont » sans « clients » : le parent apparaît, mais ne s'ouvre pas.
        for (int i = f.name().indexOf('/'); i > 0; i = f.name().indexOf('/', i + 1)) all.putIfAbsent(f.name().substring(0, i), null);
        all.put(f.name(), f);
      }
      for (var e : all.entrySet()) {
        if (!p.matcher(e.getKey()).matches()) continue;
        var flags = new ArrayList<String>();
        if (e.getValue() == null) flags.add("\\Noselect");
        flags.add(all.keySet().stream().anyMatch(n -> n.startsWith(e.getKey() + "/")) ? "\\HasChildren" : "\\HasNoChildren");
        if (e.getValue() != null && USES.containsKey(e.getValue().role() == null ? "" : e.getValue().role())) flags.add(USES.get(e.getValue().role()));
        wire.write("* " + c.name + " (" + String.join(" ", flags) + ") \"/\" " + Command.wireName(e.getKey()) + "\r\n");
      }
      ok(c, "Fini");
    }

    private void status(Command c) throws IOException {
      var f = need(c.folder(), "[NONEXISTENT] ");
      var counts = db.one("SELECT (SELECT count(*) FROM messages WHERE folder = f.id), (SELECT count(*) FROM messages WHERE folder = f.id AND NOT '\\Seen' = ANY (flags)), next FROM folders f WHERE id = ?", r -> new long[] {r.getLong(1), r.getLong(2), r.getLong(3)}, f.id());
      var out = new ArrayList<String>();
      for (var item : Command.words(c.list())) out.add(item.toUpperCase(Locale.ROOT) + " " + switch (item.toUpperCase(Locale.ROOT)) { case "MESSAGES" -> counts[0]; case "UNSEEN" -> counts[1]; case "UIDNEXT" -> counts[2]; case "UIDVALIDITY" -> f.validity(); case "RECENT" -> 0; default -> throw new Bad("Demande inconnue : " + item); });
      wire.write("* STATUS " + Command.wireName(f.name()) + " (" + String.join(" ", out) + ")\r\n");
      ok(c, "Fini");
    }

    private void select(Command c) throws IOException {
      folder = null;
      entries.clear();
      var f = need(c.folder(), "[NONEXISTENT] ");
      readOnly = c.name.equals("EXAMINE");
      seenChanges = seenGone = 0;
      db.tx(tx -> {
        // Une seule requête : la liste et le point de départ des nouveautés vont ensemble.
        tx.each("SELECT 0 AS uid, 0 AS id, '{}'::text[] AS flags, version FROM accounts WHERE id = ? UNION ALL SELECT uid, id, flags, 0 FROM messages WHERE folder = ? ORDER BY uid", r -> {
          if (r.getLong("uid") == 0) seenChanges = seenGone = r.getLong("version"); else entries.add(new Entry(r.getLong("uid"), r.getLong("id"), Db.strings(r, "flags")));
          return null;
        }, who.id(), f.id());
        return null;
      });
      folder = mailbox.folder(who.id(), f.id());
      words.clear();
      for (var e : entries) learn(e.flags);
      var flags = marks();
      wire.write("* FLAGS (" + flags + ")\r\n* OK [PERMANENTFLAGS (" + (readOnly ? "" : flags + " \\*") + ")] Marques\r\n* " + entries.size() + " EXISTS\r\n* 0 RECENT\r\n");
      for (int i = 0; i < entries.size(); i++) if (!entries.get(i).flags.contains(Mailbox.SEEN)) { wire.write("* OK [UNSEEN " + (i + 1) + "] Premier non lu\r\n"); break; }
      wire.write("* OK [UIDVALIDITY " + folder.validity() + "] Version\r\n* OK [UIDNEXT " + Math.max(folder.next(), entries.isEmpty() ? 1 : entries.getLast().uid + 1) + "] Prochain\r\n");
      ok(c, readOnly ? "[READ-ONLY] Ouvert" : "[READ-WRITE] Ouvert");
    }

    private boolean learn(List<String> flags) { boolean news = false; for (var x : flags) if (!x.startsWith("\\")) news |= words.add(x); return news; }
    private String marks() { return "\\Answered \\Flagged \\Deleted \\Seen \\Draft" + (words.isEmpty() ? "" : " " + String.join(" ", words)); }

    private void append(Command c) throws IOException {
      var f = need(c.folder(), "[TRYCREATE] ");
      List<String> flags = c.peek() instanceof List ? flags(c.list()) : List.of();
      Instant date = clock.instant();
      var raw = c.text();
      if (c.more()) {
        var d = Dates.parse(raw);
        if (d == null) throw new Bad("Date mal écrite");
        date = d.toInstant();
        raw = c.text();
      }
      c.end();
      if (raw.isEmpty()) throw new Problem(400, "BAD", "Message vide");
      var bytes = raw.getBytes(StandardCharsets.ISO_8859_1);
      var when = date;
      var placed = mailbox.change(who.id(), (tx, v) -> Mailbox.place(tx, v, who.id(), f.id(), Mailbox.store(tx, bytes, null), flags, when));
      if (folder != null) sync(true, 0);
      ok(c, "[APPENDUID " + f.validity() + " " + placed.uid() + "] Rangé");
    }
    private static List<String> flags(List<Object> list) {
      var out = Command.words(list);
      for (var f : out) if (f.isEmpty() || f.length() > 100 || f.startsWith("\\") && !Set.of("\\seen", "\\flagged", "\\answered", "\\deleted", "\\draft", "\\recent").contains(f.toLowerCase(Locale.ROOT)) || !f.matches("\\\\?[^\\x00-\\x20\\x7f-\\xff(){%*\"\\\\\\]]+")) throw new Bad("Marque inconnue : " + f);
      return out;
    }

    private void idle(Command c) throws IOException {
      wire.say("+ J'attends");
      var signal = new Semaphore(1);
      var done = new boolean[1];
      var trouble = new IOException[1];
      try (var watch = hub.watch(who.id(), signal::release)) {
        // Un fil annonce pendant que celui-ci guette la fin.
        var teller = Thread.ofVirtual().start(() -> {
          try {
            while (true) { signal.acquire(); signal.drainPermits(); if (done[0]) return; if (folder != null) { sync(true, 0); wire.flush(); } }
          } catch (InterruptedException e) {
            /* fini */
          } catch (IOException e) {
            trouble[0] = e;
          } catch (RuntimeException e) {
            trouble[0] = new IOException(e);
          }
          if (trouble[0] != null) wire.close();
        });
        var line = wire.line(1000);
        done[0] = true;
        signal.release();
        teller.join();
        if (trouble[0] != null || line == null) throw trouble[0] != null ? trouble[0] : new IOException("parti");
        if (!line.equalsIgnoreCase("DONE")) throw new Bad("DONE attendu");
      } catch (IOException | Bad e) {
        throw e;
      } catch (Exception e) {
        throw new IOException(e);
      }
      ok(c, "Fini");
    }

    // Dossier ouvert

    private record Change(long uid, long id, List<String> flags, long version, boolean gone) {}

    /**
     * Annonce ce qui a changé depuis la dernière fois. gone : dire aussi ce qui est parti, ce qui décale les numéros ;
     * interdit pendant les commandes qui s'en servent. quiet : version de nos propres changements, à ne pas répéter.
     */
    private void sync(boolean gone, long quiet) throws IOException {
      long since = Math.min(seenChanges, seenGone);
      var changes = db.list("SELECT uid, id, flags, version, false AS gone FROM messages WHERE folder = ? AND version > ? UNION ALL SELECT uid, 0, '{}', version, true FROM removed WHERE folder = ? AND version > ? ORDER BY uid",
          r -> new Change(r.getLong("uid"), r.getLong("id"), Db.strings(r, "flags"), r.getLong("version"), r.getBoolean("gone")), folder.id(), since, folder.id(), since);
      if (gone) {
        var left = new HashSet<Long>();
        for (var x : changes) if (x.gone && x.version > seenGone) left.add(x.uid);
        for (int i = entries.size() - 1; i >= 0 && !left.isEmpty(); i--) if (left.remove(entries.get(i).uid)) { entries.remove(i); wire.write("* " + (i + 1) + " EXPUNGE\r\n"); }
      }
      boolean news = false;
      for (var x : changes) if (!x.gone && x.version > seenChanges) news |= learn(x.flags);
      if (news) wire.write("* FLAGS (" + marks() + ")\r\n");
      int before = entries.size();
      var changed = new HashMap<Long, Change>();
      long last = entries.isEmpty() ? 0 : entries.getLast().uid;
      for (var x : changes) if (!x.gone && x.version > seenChanges) { if (x.uid > last) entries.add(new Entry(x.uid, x.id, x.flags)); else changed.put(x.uid, x); }
      if (entries.size() != before) wire.write("* " + entries.size() + " EXISTS\r\n");
      if (!changed.isEmpty()) for (int i = 0; i < before; i++) {
        var e = entries.get(i);
        var x = changed.get(e.uid);
        if (x == null) continue;
        boolean same = e.flags.equals(x.flags);
        e.flags = x.flags;
        if (x.version != quiet && !same) wire.write("* " + (i + 1) + " FETCH (UID " + e.uid + " FLAGS (" + String.join(" ", e.flags) + "))\r\n");
      }
      for (var x : changes) { seenChanges = Math.max(seenChanges, x.version); if (gone) seenGone = Math.max(seenGone, x.version); }
    }

    private void opened(Command c) throws IOException {
      boolean byUid = c.name.equals("UID");
      if (byUid) c.name = c.upper();
      switch (c.name) {
        case "CLOSE", "UNSELECT" -> {
          if (byUid) throw new Bad("Commande inconnue");
          if (c.name.equals("CLOSE") && !readOnly) expunge(null);
          folder = null;
          entries.clear();
          ok(c, "Fermé");
        }
        case "EXPUNGE" -> { writable(); expunge(byUid ? Numbers.parse(c.text(), last()) : null); sync(true, 0); ok(c, "Fini"); }
        case "SEARCH" -> search(c, byUid);
        case "FETCH" -> fetch(c, byUid);
        case "STORE" -> store(c, byUid);
        case "COPY", "MOVE" -> transfer(c, byUid);
        default -> throw new Bad("Commande inconnue");
      }
    }
    private long last() { return entries.isEmpty() ? 0 : entries.getLast().uid; }
    private void writable() { if (readOnly) throw new Problem(403, "READONLY", "Dossier ouvert en lecture seule"); }

    /** Les rangs (à partir de zéro) des messages désignés. */
    private List<Integer> pick(String set, boolean byUid) {
      var n = Numbers.parse(set, byUid ? last() : entries.size());
      var out = new ArrayList<Integer>();
      if (!byUid) for (var r : n.ranges()) if (r[1] > entries.size() || r[0] == 0) { if (entries.isEmpty() && set.contains("*")) return out; throw new Bad("Pas de message à ce numéro"); }
      for (int i = 0; i < entries.size(); i++) if (n.has(byUid ? entries.get(i).uid : i + 1)) out.add(i);
      return out;
    }
    private List<Long> ids(List<Integer> picked) { return picked.stream().map(i -> entries.get(i).id).toList(); }

    private void expunge(Numbers only) {
      mailbox.change(who.id(), (tx, v) -> {
        var ids = tx.list("SELECT id, uid FROM messages WHERE folder = ? AND '\\Deleted' = ANY (flags)", r -> new long[] {r.getLong(1), r.getLong(2)}, folder.id());
        Mailbox.delete(tx, v, who.id(), ids.stream().filter(x -> only == null || only.has(x[1])).map(x -> x[0]).toList());
        return null;
      });
    }

    private void search(Command c, boolean byUid) throws IOException {
      var keys = new ArrayList<>(c.rest());
      if (keys.size() > 1 && keys.getFirst() instanceof Word w && w.text().equalsIgnoreCase("CHARSET")) {
        keys.removeFirst();
        if (!(keys.removeFirst() instanceof Word set) || !Set.of("UTF-8", "US-ASCII").contains(set.text().toUpperCase(Locale.ROOT))) throw new Problem(400, "BAD", "[BADCHARSET (UTF-8 US-ASCII)] Jeu de caractères inconnu");
      }
      var known = new ArrayList<Search.Candidate>(entries.size());
      for (int i = 0; i < entries.size(); i++) { var x = new Search.Candidate(); x.number = i + 1; x.uid = entries.get(i).uid; x.flags = entries.get(i).flags; known.add(x); }
      // Tout calculer d'abord : une recherche refusée ne doit pas laisser une ligne commencée.
      var found = new Search(keys, entries.size(), last()).run(db, folder.id(), known);
      wire.write("* SEARCH");
      for (var x : found) wire.write(" " + (byUid ? x.uid : x.number));
      wire.write("\r\n");
      sync(byUid, 0);
      ok(c, "Fini");
    }

    private void store(Command c, boolean byUid) throws IOException {
      writable();
      var picked = pick(c.text(), byUid);
      var how = c.upper();
      var flags = c.peek() instanceof List ? flags(c.list()) : flags(new ArrayList<>(c.rest()));
      boolean silent = how.endsWith(".SILENT");
      var ids = ids(picked);
      long version = mailbox.change(who.id(), (tx, v) -> {
        switch (silent ? how.substring(0, how.length() - 7) : how) {
          case "FLAGS" -> Mailbox.setFlags(tx, v, who.id(), ids, flags);
          case "+FLAGS" -> Mailbox.flag(tx, v, who.id(), ids, flags, List.of());
          case "-FLAGS" -> Mailbox.flag(tx, v, who.id(), ids, List.of(), flags);
          default -> throw new Bad("FLAGS, +FLAGS ou -FLAGS");
        }
        return v;
      });
      sync(false, version);
      if (!silent) for (int i : picked) wire.write("* " + (i + 1) + " FETCH (" + (byUid ? "UID " + entries.get(i).uid + " " : "") + "FLAGS (" + String.join(" ", entries.get(i).flags) + "))\r\n");
      if (byUid) sync(true, 0);
      ok(c, "Fini");
    }

    private void transfer(Command c, boolean byUid) throws IOException {
      if (c.name.equals("MOVE")) writable();
      var picked = pick(c.text(), byUid);
      var to = need(c.folder(), "[TRYCREATE] ");
      var pairs = mailbox.change(who.id(), (tx, v) -> c.name.equals("COPY") || to.id() == folder.id() ? Mailbox.copy(tx, v, who.id(), ids(picked), to.id()) : Mailbox.move(tx, v, who.id(), ids(picked), to.id()));
      var code = pairs.isEmpty() ? "" : "[COPYUID " + to.validity() + " " + set(pairs, 0) + " " + set(pairs, 1) + "] ";
      if (c.name.equals("MOVE") && !pairs.isEmpty()) { wire.write("* OK " + code + "Fait\r\n"); code = ""; }
      sync(c.name.equals("MOVE") || byUid, 0);
      ok(c, code + "Fini");
    }
    private static String set(List<long[]> pairs, int side) {
      var out = new StringBuilder();
      for (int i = 0; i < pairs.size(); ) {
        int j = i;
        while (j + 1 < pairs.size() && pairs.get(j + 1)[side] == pairs.get(j)[side] + 1) j++;
        out.append(out.isEmpty() ? "" : ",").append(pairs.get(i)[side]).append(j > i ? ":" + pairs.get(j)[side] : "");
        i = j + 1;
      }
      return out.toString();
    }

    private record Loaded(byte[] raw, Instant received, long size, String envelope, String structure) {}

    private void fetch(Command c, boolean byUid) throws IOException {
      var picked = pick(c.text(), byUid);
      var what = c.peek();
      if (c.rest().size() != 1) throw new Bad("Demande mal écrite");
      var f = new Fetch(what);
      if (byUid) f.simple.add("UID");
      var news = new HashSet<Long>();
      if (f.marksSeen && !readOnly) {
        var unread = picked.stream().filter(i -> !entries.get(i).flags.contains(Mailbox.SEEN)).toList();
        if (!unread.isEmpty()) {
          for (int i : unread) news.add(entries.get(i).uid);
          long version = mailbox.change(who.id(), (tx, v) -> { Mailbox.flag(tx, v, who.id(), ids(unread), List.of(Mailbox.SEEN), List.of()); return v; });
          sync(false, version);
        }
      }
      boolean raw = !f.sections.isEmpty(), row = raw || f.simple.stream().anyMatch(s -> !s.equals("UID") && !s.equals("FLAGS"));
      var sql = "SELECT m.id, m.received, length(c.raw) AS size" + (raw ? f.headOnly() ? ", substring(c.raw FROM 1 FOR c.head) AS raw" : ", c.raw" : ", NULL::bytea AS raw") + (f.simple.contains("ENVELOPE") ? ", c.envelope" : ", NULL AS envelope") + (f.simple.contains("BODYSTRUCTURE") || f.simple.contains("BODY") ? ", c.structure" : ", NULL AS structure") + " FROM messages m JOIN contents c ON c.id = m.content WHERE m.id = ANY (?)";
      boolean missing = false;
      int step = !raw ? 500 : f.headOnly() ? 200 : 8;
      for (int from = 0; from < picked.size(); from += step) {
        var some = picked.subList(from, Math.min(picked.size(), from + step));
        var loaded = new HashMap<Long, Loaded>();
        if (row) db.list(sql, r -> loaded.put(r.getLong("id"), new Loaded(r.getBytes("raw"), Db.instant(r, "received"), r.getLong("size"), r.getString("envelope"), r.getString("structure"))), (Object) ids(some).toArray(Long[]::new));
        for (int i : some) {
          var l = loaded.get(entries.get(i).id);
          if (row && l == null) missing = true; else answer(i, f, l, news.contains(entries.get(i).uid));
        }
      }
      sync(byUid, 0);
      if (missing) wire.sayText(c.tag + " NO [EXPUNGEISSUED] Certains messages n'existent plus"); else ok(c, "Fini");
    }

    private void answer(int i, Fetch f, Loaded l, boolean justRead) throws IOException {
      var e = entries.get(i);
      var out = new ArrayList<String>();
      for (var s : f.simple) out.add(switch (s) {
        case "UID" -> "UID " + e.uid;
        case "FLAGS" -> "FLAGS (" + String.join(" ", e.flags) + ")";
        case "INTERNALDATE" -> "INTERNALDATE \"" + Dates.imap(l.received) + "\"";
        case "RFC822.SIZE" -> "RFC822.SIZE " + l.size;
        case "ENVELOPE" -> "ENVELOPE " + l.envelope;
        case "BODYSTRUCTURE" -> "BODYSTRUCTURE " + l.structure;
        default -> "BODY " + Shape.plain(l.structure);
      });
      if (justRead && !f.simple.contains("FLAGS")) out.add("FLAGS (" + String.join(" ", e.flags) + ")");
      wire.write("* " + (i + 1) + " FETCH (" + String.join(" ", out));
      if (!f.sections.isEmpty()) {
        var part = Part.parse(l.raw);
        boolean first = out.isEmpty();
        for (var s : f.sections) {
          var bytes = Fetch.read(part, s);
          wire.write((first ? "" : " ") + s.label() + " ");
          first = false;
          if (bytes == null) wire.write("NIL"); else wire.write("{" + bytes.length + "}\r\n").write(bytes, 0, bytes.length);
        }
      }
      wire.write(")\r\n");
    }
  }
}
