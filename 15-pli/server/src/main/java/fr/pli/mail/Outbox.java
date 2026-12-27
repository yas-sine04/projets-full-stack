package fr.pli.mail;

import fr.pli.Db;
import fr.pli.Settings;
import fr.pli.mime.Composer;
import fr.pli.mime.Message;
import fr.pli.smtp.SmtpClient;
import fr.pli.smtp.SmtpClient.Answer;
import fr.pli.trust.Dkim;
import fr.pli.trust.Dns;
import java.io.IOException;
import java.net.InetAddress;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.slf4j.LoggerFactory;

/** Fait partir le courrier en attente. Plusieurs serveurs peuvent s'y mettre : chacun prend des envois différents. */
public final class Outbox implements AutoCloseable {
  private record Item(long id, Long account, String sender, String recipient, long content, Instant created, int attempts) {}
  /** Un serveur qui meurt pendant un envoi le laisse aux autres au bout de ce délai, plus long que le plus long des envois. */
  private static final int LEASE = 900;
  private static final long GIVE_UP = 3 * 86_400L;

  private final Db db;
  private final Settings settings;
  private final Accounts accounts;
  private final Post post;
  private final Dns dns;
  private final Clock clock;
  private final int port;
  private final Semaphore wake = new Semaphore(0), slots = new Semaphore(40);
  private volatile boolean closed;

  /** port : celui des autres serveurs. 25, sauf dans les tests. */
  public Outbox(Db db, Settings settings, Accounts accounts, Post post, Dns dns, Clock clock, int port) {
    this.db = db; this.settings = settings; this.accounts = accounts; this.post = post; this.dns = dns; this.clock = clock; this.port = port;
    Thread.ofPlatform().daemon().name("envois").start(this::loop);
  }
  public void wake() { wake.release(); }

  private void loop() {
    while (!closed) {
      try {
        while (!closed && round() > 0) { /* encore */ }
        if (wake.tryAcquire(1, TimeUnit.SECONDS)) wake.drainPermits();
      } catch (InterruptedException e) {
        return;
      } catch (RuntimeException e) {
        if (closed) return;
        LoggerFactory.getLogger(Outbox.class).error("Envois interrompus, nouvel essai", e);
        try { Thread.sleep(2000); } catch (InterruptedException x) { return; }
      }
    }
  }

  private int round() throws InterruptedException {
    slots.acquire();
    slots.release();
    var now = clock.instant();
    var items = db.list("""
        UPDATE outbox SET next = ?, attempts = attempts + 1 WHERE id IN (SELECT id FROM outbox WHERE next <= ? ORDER BY next LIMIT 50 FOR UPDATE SKIP LOCKED) RETURNING *""",
        r -> new Item(r.getLong("id"), r.getObject("account", Long.class), r.getString("sender"), r.getString("recipient"), r.getLong("content"), Db.instant(r, "created"), r.getInt("attempts")), now.plusSeconds(LEASE), now);
    // Un seul envoi pour toutes les personnes d'un même domaine.
    for (var group : items.stream().collect(Collectors.groupingBy(i -> i.content + " " + i.sender + " " + Accounts.domain(i.recipient))).values()) {
      slots.acquire();
      Thread.ofVirtual().start(() -> { try { send(group); } catch (RuntimeException e) { if (!closed) LoggerFactory.getLogger(Outbox.class).error("Envoi interrompu, il sera repris", e); } finally { slots.release(); } });
    }
    return items.size();
  }

  private void send(List<Item> group) {
    var first = group.getFirst();
    var domain = Accounts.domain(first.recipient);
    var raw = db.one("SELECT raw FROM contents WHERE id = ?", r -> r.getBytes(1), first.content);
    Map<String, Answer> answers;
    try {
      answers = accounts.local(domain) ? inside(group, raw) : outside(domain, first, group.stream().map(Item::recipient).toList(), sign(raw, first));
    } catch (Dns.Unavailable | IOException e) {
      var a = new Answer(451, e.getMessage() == null ? e.toString() : e.getMessage());
      answers = group.stream().collect(Collectors.toMap(Item::recipient, i -> a, (x, y) -> x));
    }
    var failed = new ArrayList<Map.Entry<Item, Answer>>();
    for (var i : group) {
      var a = answers.getOrDefault(i.recipient, new Answer(451, "pas de réponse"));
      boolean old = i.created.plusSeconds(GIVE_UP).isBefore(clock.instant());
      if (a.ok()) db.run("DELETE FROM outbox WHERE id = ?", i.id);
      else if (a.never() || old) failed.add(Map.entry(i, a));
      // 1, 2, 4… minutes, puis toutes les deux heures.
      else db.run("UPDATE outbox SET next = ?, error = ? WHERE id = ?", clock.instant().plusSeconds(Math.min(7200, 60L << Math.min(10, i.attempts - 1))), a.code() + " " + a.text(), i.id);
    }
    if (!failed.isEmpty()) giveUp(first, failed, raw);
  }

  private Map<String, Answer> inside(List<Item> group, byte[] raw) {
    var out = new LinkedHashMap<String, Answer>();
    var receivers = new TreeMap<Long, String>();
    for (var i : group) {
      var found = accounts.receivers(i.recipient);
      out.put(i.recipient, found.isEmpty() ? new Answer(550, "Personne n'a cette adresse") : new Answer(250, ""));
      for (var id : found) receivers.putIfAbsent(id, i.recipient);
    }
    if (!receivers.isEmpty()) post.deliver(raw, group.getFirst().sender, receivers, new Post.Trust("interne", List.of(), "pass", new Message(raw).from().host()), false);
    return out;
  }

  private byte[] sign(byte[] raw, Item i) {
    var domain = new Message(raw).from().host().toLowerCase(java.util.Locale.ROOT);
    var key = db.one("SELECT selector, private_key FROM domains WHERE name = ?", r -> new String[] {r.getString(1), r.getString(2)}, domain);
    if (key == null) return raw;
    try {
      return Dkim.sign(raw, domain, key[0], KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(key[1]))), clock.instant());
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  private Map<String, Answer> outside(String domain, Item first, List<String> recipients, byte[] raw) throws Dns.Unavailable, IOException {
    if (settings.relay() != null) {
      var at = settings.relay().split(":");
      return SmtpClient.send(InetAddress.getByName(at[0]), at.length > 1 ? Integer.parseInt(at[1]) : 587, at[0], settings.host(), settings.relayUser() == null ? null : new SmtpClient.Login(settings.relayUser(), settings.relayPassword()), first.sender, recipients, raw);
    }
    var ascii = java.net.IDN.toASCII(domain, java.net.IDN.ALLOW_UNASSIGNED);
    var hosts = new ArrayList<>(dns.mx(ascii).stream().map(Dns.Mx::host).toList());
    // MX vide (RFC 7505) : ce domaine annonce qu'il ne reçoit pas de courrier.
    if (hosts.equals(List.of(""))) return recipients.stream().collect(Collectors.toMap(r -> r, r -> new Answer(556, domain + " ne reçoit pas de courrier"), (a, b) -> a));
    if (hosts.isEmpty()) hosts.add(ascii);
    IOException last = null;
    boolean known = false;
    for (var host : hosts.subList(0, Math.min(5, hosts.size()))) {
      var ips = new ArrayList<>(dns.a(host));
      ips.addAll(dns.aaaa(host));
      for (var ip : ips.subList(0, Math.min(3, ips.size()))) {
        known = true;
        // Un domaine étranger ne doit pas servir à atteindre nos machines internes, ni ce serveur lui-même.
        if (!settings.privateNetwork() && (ip.isLoopbackAddress() || ip.isSiteLocalAddress() || ip.isLinkLocalAddress() || ip.isAnyLocalAddress() || ip.isMulticastAddress() || ip.getAddress().length == 16 && (ip.getAddress()[0] & 0xfe) == 0xfc)) { last = new IOException(host + " désigne une adresse interne"); continue; }
        try { return SmtpClient.send(ip, port, host, settings.host(), null, first.sender, recipients, raw); } catch (IOException e) { last = new IOException(host + " : " + e.getMessage()); }
      }
    }
    if (!known) return recipients.stream().collect(Collectors.toMap(r -> r, r -> new Answer(550, "le domaine " + domain + " n'existe pas ou ne reçoit pas de courrier"), (a, b) -> a));
    throw last;
  }

  /** Avis de non-remise, dans la boîte de la personne. Il ne part jamais ailleurs : l'adresse d'un inconnu peut être fausse. */
  private void giveUp(Item first, List<Map.Entry<Item, Answer>> failed, byte[] raw) {
    db.tx(tx -> {
      var email = first.account == null || first.sender.isEmpty() ? null : tx.one("SELECT email FROM accounts WHERE id = ?", r -> r.getString(1), first.account);
      if (email != null) {
        var original = new Message(raw);
        var list = failed.stream().map(f -> "  " + f.getKey().recipient + "\n    " + f.getValue().code() + " " + f.getValue().text().replace("\n", "\n    ")).collect(Collectors.joining("\n"));
        var refs = original.id() == null ? List.<String>of() : List.of(original.id());
        var notice = new Composer().date(clock.instant()).header("From", "\"Pli\" <postmaster@" + settings.host() + ">").header("To", email).subject("Message non remis : " + original.subject()).header("Message-ID", "<" + Composer.newId(settings.host()) + ">").ids("In-Reply-To", refs).ids("References", refs).header("Auto-Submitted", "auto-replied")
            .text("Votre message « " + original.subject() + " » n'a pas pu être remis à :\n\n" + list + "\n\nVérifiez l'adresse. Si elle est bonne, le texte ci-dessus vient du serveur de votre correspondant.\n").build();
        long content = Mailbox.store(tx, notice, null);
        Mailbox.change(tx, first.account, (t, v) -> Mailbox.place(t, v, first.account, Mailbox.byRole(t, first.account, "inbox").id(), content, List.of(), clock.instant()));
      }
      for (var f : failed) tx.run("DELETE FROM outbox WHERE id = ?", f.getKey().id);
      return null;
    });
  }
  @Override public void close() { closed = true; wake.release(); }
}
