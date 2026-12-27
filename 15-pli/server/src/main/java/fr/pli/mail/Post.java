package fr.pli.mail;

import com.fasterxml.jackson.databind.ObjectMapper;
import fr.pli.Db;
import fr.pli.mime.Address;
import fr.pli.mime.Composer;
import fr.pli.mime.Headers;
import fr.pli.mime.Message;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** La distribution : ce qui arrive est rangé, ce qui part est mis en file. */
public final class Post {
  public static final ObjectMapper JSON = new ObjectMapper();
  /** Ce que SPF, DKIM et DMARC ont dit. dmarc : pass, fail ou none. domain : celui de l'adresse affichée. */
  public record Trust(String spf, List<String> dkim, String dmarc, String domain) {}
  private record Rule(String field, String contains, Long folder, boolean read, boolean star) {}

  private final Db db;
  private final Accounts accounts;
  private final Clock clock;
  private final int hourly;
  public Post(Db db, Accounts accounts, Clock clock, int hourly) { this.db = db; this.accounts = accounts; this.clock = clock; this.hourly = hourly; }

  /**
   * Range un message chez toutes ces personnes, ou chez aucune : le serveur d'en face ne sait pas recommencer à moitié.
   * suspect : le mettre dans les indésirables.
   */
  public void deliver(byte[] raw, String sender, Map<Long, String> receivers, Trust trust, boolean suspect) {
    db.tx(tx -> {
      long content = Mailbox.store(tx, raw, trust == null ? null : json(trust));
      var m = new Message(raw);
      // Toujours dans le même ordre : deux messages simultanés ne peuvent pas s'attendre l'un l'autre.
      for (var e : new TreeMap<>(receivers).entrySet()) {
        long account = e.getKey();
        if (tx.one("SELECT 1 FROM accounts WHERE id = ?", r -> 1, account) == null) continue;
        Mailbox.change(tx, account, (t, version) -> {
          var flags = new LinkedHashSet<String>();
          long folder = suspect ? Mailbox.byRole(t, account, "junk").id() : sort(t, account, m, flags);
          Mailbox.place(t, version, account, folder, content, flags, clock.instant());
          // On avait écrit à une adresse sans connaître le nom : sa réponse nous l'apprend.
          if (!suspect && m.from().name() != null) t.run("UPDATE contacts SET name = ? WHERE account = ? AND address = ? AND name IS NULL", m.from().name(), account, Accounts.normal(m.from().email()));
          return null;
        });
        if (!suspect) answerAway(tx, account, e.getValue(), sender, m);
      }
      return null;
    });
  }

  private static long sort(Db.Tx tx, long account, Message m, Collection<String> flags) throws SQLException {
    Long folder = null;
    for (var r : tx.list("SELECT * FROM rules WHERE account = ? ORDER BY id", x -> new Rule(x.getString("field"), x.getString("contains"), x.getObject("folder", Long.class), x.getBoolean("read"), x.getBoolean("star")), account)) {
      var text = switch (r.field) { case "subject" -> m.subject(); case "from" -> m.from().name() + " " + m.from().email(); default -> { var all = new ArrayList<>(m.addresses("To")); all.addAll(m.addresses("Cc")); yield all.toString(); } };
      if (!text.toLowerCase(Locale.ROOT).contains(r.contains.toLowerCase(Locale.ROOT))) continue;
      if (folder == null) folder = r.folder;
      if (r.read) flags.add(Mailbox.SEEN);
      if (r.star) flags.add(Mailbox.FLAGGED);
    }
    return folder != null ? folder : Mailbox.byRole(tx, account, "inbox").id();
  }

  /** Réponse d'absence : une fois tous les quatre jours par personne, et jamais à une machine (RFC 3834). */
  private void answerAway(Db.Tx tx, long account, String address, String sender, Message m) throws SQLException {
    var now = clock.instant();
    var away = tx.one("SELECT * FROM accounts WHERE id = ? AND away_until > ?", r -> new String[] {r.getString("email"), r.getString("name"), r.getString("away_subject"), r.getString("away_text")}, account, now);
    if (away == null || !Address.valid(sender)) return;
    var h = m.root.headers;
    var auto = h.get("Auto-Submitted");
    if (auto != null && !auto.equalsIgnoreCase("no") || h.get("List-Id") != null || h.get("List-Unsubscribe") != null || h.get("Precedence") != null && h.get("Precedence").matches("(?i)bulk|list|junk") || sender.matches("(?i)(mailer-daemon|no-?reply|ne-?pas-?repondre|postmaster|bounces?).*")) return;
    // Seulement si le message lui est vraiment adressé, pas en copie cachée d'un envoi en nombre.
    var named = new ArrayList<>(m.addresses("To"));
    named.addAll(m.addresses("Cc"));
    if (named.stream().noneMatch(a -> a.email().equalsIgnoreCase(address) || a.email().equalsIgnoreCase(away[0])) || sender.equalsIgnoreCase(away[0])) return;
    if (tx.run("INSERT INTO away_replies VALUES (?, ?, ?) ON CONFLICT (account, address) DO UPDATE SET at = excluded.at WHERE away_replies.at < ?", account, Accounts.normal(sender), now, now.minusSeconds(4 * 86_400)) == 0) return;
    var refs = m.id() == null ? List.<String>of() : List.of(m.id());
    var raw = new Composer().date(now).addresses("From", List.of(new Address(away[1], away[0].substring(0, away[0].lastIndexOf('@')), Accounts.domain(away[0])))).header("To", sender)
        .subject(away[2].isBlank() ? "Absence : " + m.subject() : away[2]).header("Message-ID", "<" + Composer.newId(Accounts.domain(away[0])) + ">").ids("In-Reply-To", refs).ids("References", refs).header("Auto-Submitted", "auto-replied").text(away[3]).build();
    queue(tx, account, "", List.of(sender), Mailbox.store(tx, raw, null), null, now);
  }

  static void queue(Db.Tx tx, Long account, String sender, Collection<String> recipients, long content, Long message, Instant when) throws SQLException {
    for (var r : recipients) tx.run("INSERT INTO outbox (account, sender, recipient, content, message, next) VALUES (?, ?, ?, ?, ?, ?)", account, sender, r, content, message, when);
    tx.one("SELECT pg_notify('pli', 'outbox')", r -> null);
  }

  /** Un compte volé ne doit pas inonder la planète. */
  private void limit(Db.Tx tx, long account, int count) throws SQLException {
    tx.one("SELECT id FROM accounts WHERE id = ? FOR UPDATE", r -> null, account);
    if (tx.id("SELECT coalesce(sum(recipients), 0) FROM sent_log WHERE account = ? AND at > ?", account, clock.instant().minusSeconds(3600)) + count > hourly) throw new Problem(429, "TOO_MANY", hourly + " destinataires par heure au plus. Réessayez plus tard.");
    tx.run("INSERT INTO sent_log VALUES (?, ?, ?)", account, clock.instant(), count);
  }

  /** Vérifie les destinataires d'ici tout de suite : mieux vaut le dire à la personne pendant qu'elle écrit. */
  public void checkRecipient(String address) {
    if (!Address.valid(address)) throw Problem.bad("L'adresse « " + address + " » n'est pas valide.");
    if (accounts.local(Accounts.domain(address)) && accounts.receivers(address).isEmpty()) throw Problem.bad("Personne n'a l'adresse " + address + ".");
  }

  /** Un message remis par un logiciel de courrier. */
  public void submit(long account, String sender, Set<String> recipients, byte[] raw) {
    var from = new Message(raw).addresses("From");
    if (from.size() != 1 || !accounts.owns(account, from.getFirst().email())) throw new Problem(403, "NOT_YOURS", "L'adresse de l'expéditeur n'est pas la vôtre.");
    var ready = outgoing(raw, Accounts.domain(sender));
    db.tx(tx -> { limit(tx, account, recipients.size()); queue(tx, account, sender, recipients, Mailbox.store(tx, ready, null), null, clock.instant()); return null; });
  }

  /** Sans copie cachée, et avec la date et l'identifiant s'ils manquaient. */
  byte[] outgoing(byte[] raw, String domain) {
    var h = new Headers(raw, 0, raw.length);
    var out = new ByteArrayOutputStream(raw.length + 200);
    if (h.get("Date") == null) out.writeBytes(("Date: " + fr.pli.mime.Dates.header(clock.instant()) + "\r\n").getBytes(StandardCharsets.US_ASCII));
    if (h.get("Message-ID") == null) out.writeBytes(("Message-ID: <" + Composer.newId(domain) + ">\r\n").getBytes(StandardCharsets.US_ASCII));
    int at = 0;
    for (var f : h.fields) if (Set.of("bcc", "return-path").contains(f.name().toLowerCase(Locale.ROOT))) { out.write(raw, at, f.start() - at); at = f.end(); }
    out.write(raw, at, raw.length - at);
    return out.toByteArray();
  }

  /**
   * Envoie un message écrit dans le webmail. Il est rangé dans « Envoyés » tout de suite et part après delay secondes, le
   * temps de changer d'avis. draft : le brouillon qu'il remplace. answered : le message auquel il répond.
   */
  public long send(long account, String sender, Set<String> recipients, byte[] raw, Long draft, Long answered, int delay) {
    for (var r : recipients) checkRecipient(r);
    if (recipients.isEmpty()) throw Problem.bad("Il faut au moins un destinataire.");
    if (recipients.size() > 100) throw Problem.bad("100 destinataires au plus.");
    return db.tx(tx -> {
      limit(tx, account, recipients.size());
      return Mailbox.change(tx, account, (t, version) -> {
        // Un brouillon déjà parti (deux onglets, deux clics) ne part pas deux fois.
        if (draft != null && t.one("SELECT 1 FROM messages m JOIN folders f ON f.id = m.folder WHERE m.id = ? AND m.account = ? AND f.role = 'drafts'", r -> 1, draft, account) == null) throw new Problem(409, "SENT", "Ce brouillon a déjà été envoyé ou supprimé.");
        long content = Mailbox.store(t, raw, null);
        var placed = Mailbox.place(t, version, account, Mailbox.byRole(t, account, "sent").id(), content, List.of(Mailbox.SEEN), clock.instant());
        if (draft != null) Mailbox.delete(t, version, account, List.of(draft));
        if (answered != null) Mailbox.flag(t, version, account, List.of(answered), List.of(Mailbox.ANSWERED), List.of());
        var ready = outgoing(raw, Accounts.domain(sender));
        queue(t, account, sender, recipients, ready.length == raw.length ? content : Mailbox.store(t, ready, null), placed.id(), clock.instant().plusSeconds(delay));
        for (var a : new Message(raw).addresses("To")) t.run("INSERT INTO contacts (account, address, name) VALUES (?, ?, ?) ON CONFLICT (account, address) DO UPDATE SET uses = contacts.uses + 1, last = now(), name = coalesce(excluded.name, contacts.name)", account, Accounts.normal(a.email()), a.name());
        return placed.id();
      });
    });
  }
  /** Rattrape un message qui n'est pas encore parti : il redevient un brouillon. */
  public void undo(long account, long message) {
    db.tx(tx -> Mailbox.change(tx, account, (t, version) -> {
      if (t.run("DELETE FROM outbox WHERE message = ? AND account = ? AND attempts = 0 AND next > ?", message, account, clock.instant()) == 0) throw new Problem(409, "GONE", "Trop tard, le message est parti.");
      Mailbox.move(t, version, account, List.of(message), Mailbox.byRole(t, account, "drafts").id());
      return null;
    }));
  }

  static String json(Object o) { try { return JSON.writeValueAsString(o); } catch (com.fasterxml.jackson.core.JsonProcessingException e) { throw new IllegalStateException(e); } }
}
