package fr.pli;

import fr.pli.imap.ImapServer;
import fr.pli.mail.Accounts;
import fr.pli.mail.Mailbox;
import fr.pli.mail.Outbox;
import fr.pli.mail.Post;
import fr.pli.smtp.Listener;
import fr.pli.smtp.SmtpServer;
import fr.pli.smtp.Tls;
import fr.pli.trust.Dns;
import fr.pli.web.WebServer;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.LoggerFactory;

/** Assemble et démarre le serveur. */
public final class App implements AutoCloseable {
  public final Db db;
  public final Mailbox mailbox;
  public final Accounts accounts;
  public final Post post;
  private final Outbox outbox;
  public final Listener smtp, submission, submissions, imap, imaps;
  public final WebServer web;
  private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(r -> Thread.ofPlatform().daemon().name("ménage").unstarted(r));

  /** port : celui où joindre les autres serveurs (25, sauf dans les tests). */
  public App(Settings s, Clock clock, Dns dns, int port) throws IOException, GeneralSecurityException {
    db = new Db(s.databaseUrl(), s.databaseUser(), s.databasePassword());
    mailbox = new Mailbox(db);
    accounts = new Accounts(db, clock);
    post = new Post(db, accounts, clock, s.hourlyRecipients());
    if (s.adminEmail() != null && db.one("SELECT 1 FROM accounts LIMIT 1", r -> 1) == null) {
      if (s.adminPassword() == null) throw new IllegalArgumentException("Il manque la variable ADMIN_PASSWORD");
      var domain = s.adminEmail().substring(s.adminEmail().lastIndexOf('@') + 1);
      if (!accounts.local(domain)) accounts.addDomain(domain);
      accounts.create(s.adminEmail(), s.adminEmail().substring(0, s.adminEmail().lastIndexOf('@')), s.adminPassword(), true);
    }
    if (s.demo()) new Demo(db, accounts, mailbox, clock).fill();
    var tls = new Tls(s.tlsCertificate(), s.tlsKey(), s.host());
    if (tls.selfSigned) LoggerFactory.getLogger(App.class).warn("Pas de certificat (TLS_CERT) : les logiciels de courrier demanderont de l'accepter");
    outbox = new Outbox(db, s, accounts, post, dns, clock, port);
    var hub = new Hub(outbox::wake);
    db.listen("pli", hub::heard);
    var mta = new SmtpServer(s, accounts, post, dns, tls, clock);
    smtp = mta.open(s.smtpPort(), false, false);
    submission = mta.open(s.submissionPort(), true, false);
    submissions = mta.open(s.submissionsPort(), true, true);
    var boxes = new ImapServer(s, db, mailbox, accounts, hub, tls, clock);
    imap = boxes.open(s.imapPort(), false);
    imaps = boxes.open(s.imapsPort(), true);
    web = new WebServer(s, db, mailbox, accounts, post, hub, dns, clock);
    worker.scheduleWithFixedDelay(() -> { try { mailbox.tidy(clock.instant()); } catch (RuntimeException e) { LoggerFactory.getLogger(App.class).error("Ménage interrompu, il sera repris", e); } }, 1, 60, TimeUnit.MINUTES);
  }
  public int httpPort() { return web.port(); }
  @Override public void close() {
    web.close();
    for (var l : List.of(smtp, submission, submissions, imap, imaps)) l.close();
    outbox.close();
    worker.shutdownNow();
    db.close();
  }
}
