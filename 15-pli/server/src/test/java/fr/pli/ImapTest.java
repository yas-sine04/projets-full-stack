package fr.pli;

import static fr.pli.TestServer.until;
import static org.assertj.core.api.Assertions.assertThat;

import fr.pli.TestServer.Talk;
import fr.pli.mail.Mailbox;
import jakarta.mail.Flags;
import jakarta.mail.Folder;
import jakarta.mail.Session;
import jakarta.mail.event.MessageCountAdapter;
import jakarta.mail.event.MessageCountEvent;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.search.SubjectTerm;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.Random;
import java.util.TreeMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.eclipse.angus.mail.imap.IMAPFolder;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class ImapTest {
  static TestServer t;
  static String password;
  @BeforeAll static void start() throws Exception { t = new TestServer(); password = t.app.accounts.addAppPassword(t.ada, "test"); }
  @AfterAll static void stop() { t.close(); }
  private static Talk open(String user, String secret) throws Exception { var s = new Talk(t.app.imap.port()); assertThat(s.imap("LOGIN " + user + "@ici.example " + secret).getLast()).startsWith("t OK"); return s; }

  /** Un vrai logiciel de courrier : Angus Mail, avec l'attente de nouveautés. */
  @Test void unLogicielDeCourrierSynchronise() throws Exception {
    var p = new Properties();
    p.put("mail.imap.starttls.enable", "true"); p.put("mail.imap.starttls.required", "true"); p.put("mail.imap.ssl.trust", "*"); p.put("mail.imap.ssl.checkserveridentity", "false");
    var session = Session.getInstance(p);
    try (var store = session.getStore("imap")) {
      store.connect("127.0.0.1", t.app.imap.port(), "ada@ici.example", password);
      var folder = store.getFolder("Été/Plage & mer");
      assertThat(folder.create(Folder.HOLDS_MESSAGES)).isTrue();
      assertThat(List.of(store.getDefaultFolder().list("*"))).extracting(Folder::getFullName).contains("INBOX", "Envoyés", "Été", "Été/Plage & mer");
      var m = new MimeMessage(session, new ByteArrayInputStream("Subject: =?utf-8?Q?D=C3=A9part?=\r\nFrom: a@x.fr\r\n\r\nValises\r\n".getBytes()));
      folder.appendMessages(new jakarta.mail.Message[] {m});
      folder.open(Folder.READ_WRITE);
      assertThat(folder.search(new SubjectTerm("départ"))).hasSize(1);
      assertThat(((String) folder.getMessage(1).getContent()).strip()).isEqualTo("Valises");
      assertThat(folder.getMessage(1).isSet(Flags.Flag.SEEN)).isTrue();
      folder.setFlags(1, 1, new Flags(Flags.Flag.DELETED), true);
      assertThat(folder.expunge()).hasSize(1);
      folder.close();

      var inbox = (IMAPFolder) store.getFolder("INBOX");
      inbox.open(Folder.READ_ONLY);
      var news = new AtomicInteger();
      inbox.addMessageCountListener(new MessageCountAdapter() { @Override public void messagesAdded(MessageCountEvent e) { news.addAndGet(e.getMessages().length); } });
      var waiting = Thread.ofVirtual().start(() -> { try { while (news.get() == 0) inbox.idle(true); } catch (jakarta.mail.MessagingException e) { /* fini */ } });
      Thread.sleep(200);
      t.arrive("zoe@ailleurs.example", "ada@ici.example", "Pendant l'attente");
      until(() -> news.get() == 1);
      waiting.join(5000);
      inbox.close();
    }
  }

  @Test void lesNumerosNeBougentPasPendantUneCommande() throws Exception {
    long folder = t.app.mailbox.createFolder(t.ada, "Numéros");
    var ids = new ArrayList<Long>();
    for (int i = 1; i <= 5; i++) { var raw = ("Subject: n" + i + "\r\n\r\nx").getBytes(); ids.add(t.app.mailbox.change(t.ada, (tx, v) -> Mailbox.place(tx, v, t.ada, folder, Mailbox.store(tx, raw, null), List.of(), java.time.Instant.now()).id())); }
    try (var s = open("ada", password)) {
      assertThat(s.imap("SELECT \"Num&AOk-ros\"")).contains("* 5 EXISTS");
      t.app.mailbox.change(t.ada, (tx, v) -> { Mailbox.delete(tx, v, t.ada, List.of(ids.get(1))); return null; });
      // Pendant une lecture, le départ n'est pas annoncé : « 3 » désigne encore le troisième.
      assertThat(s.imap("FETCH 3 (UID)")).contains("* 3 FETCH (UID 3)").noneMatch(l -> l.contains("EXPUNGE"));
      assertThat(s.imap("FETCH 1:* (UID ENVELOPE)").getLast()).startsWith("t NO [EXPUNGEISSUED]");
      assertThat(s.imap("NOOP")).contains("* 2 EXPUNGE");
      assertThat(s.imap("FETCH 3 (UID)")).contains("* 3 FETCH (UID 4)");
    }
  }

  @Test void chacunChezSoi() throws Exception {
    t.arrive("zoe@ailleurs.example", "ada@ici.example", "Privé");
    try (var s = open("bob", t.app.accounts.addAppPassword(t.bob, "x"))) {
      s.imap("SELECT INBOX");
      assertThat(s.imap("SEARCH SUBJECT priv")).contains("* SEARCH");
      assertThat(s.imap("LOGIN ada@ici.example " + password).getLast()).startsWith("t BAD");
    }
    try (var s = new Talk(t.app.imap.port())) { assertThat(s.imap("SELECT INBOX").getLast()).startsWith("t BAD"); assertThat(s.imap("LOGIN ada@ici.example " + TestServer.PASSWORD).getLast()).startsWith("t NO [AUTHENTICATIONFAILED]"); }
  }

  @Test void lesCommandesMalEcritesNeCoupentPasLaConnexion() throws Exception {
    try (var s = open("ada", password)) {
      s.imap("SELECT INBOX");
      for (var bad : List.of("FETCH", "FETCH 1", "FETCH a FLAGS", "FETCH 1:* (BODY[)", "FETCH 1:* BODY[X]", "SEARCH", "SEARCH NOT", "SEARCH (", "SEARCH SINCE hier", "STORE 1 FLAGS (\\Truc)", "LIST \"", "TRUC", "UID", "STATUS INBOX (TRUC)")) { assertThat(s.imap(bad).getLast()).as(bad).startsWith("t BAD"); s.imap("NOOP"); }
      assertThat(s.imap("APPEND INBOX {999999999}").getLast()).startsWith("t BAD [TOOBIG]");
      // Une boucle d'erreurs finit par lasser ; une bonne commande remet le compte à zéro.
      assertThat(s.imap("NOOP").getLast()).startsWith("t OK");
    }
  }

  /** Quatre sessions modifient la même boîte en même temps ; à la fin, chacune en a la même image que la base. */
  @Test void lesSessionsSimultaneesFinissentDAccord() throws Exception {
    long folder = t.app.mailbox.createFolder(t.ada, "Mêlée");
    t.app.mailbox.createFolder(t.ada, "Voisin");
    var views = new ArrayList<TreeMap<Integer, String>>();
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      var ready = new java.util.concurrent.CyclicBarrier(4);
      var tasks = new ArrayList<java.util.concurrent.Future<TreeMap<Integer, String>>>();
      for (int n = 0; n < 4; n++) {
        int seed = n;
        tasks.add(pool.submit(() -> {
          var random = new Random(seed);
          var view = new ArrayList<String>();
          try (var s = open("ada", password)) {
            follow(view, s.imap("SELECT \"M&AOo-l&AOk-e\""));
            for (int i = 0; i < 120; i++) {
              int k = random.nextInt(10), who = view.isEmpty() ? 0 : 1 + random.nextInt(view.size());
              follow(view, s.imap(k < 4 || who == 0 ? "APPEND \"M&AOo-l&AOk-e\" {" + 14 + "+}\r\nSubject: x\r\n\r\n" : k < 6 ? "STORE " + who + (random.nextBoolean() ? " +" : " -") + "FLAGS (\\Flagged)" : k == 6 ? "STORE " + who + " +FLAGS.SILENT (\\Deleted)" : k == 7 ? "EXPUNGE" : k == 8 ? "MOVE " + who + " Voisin" : "NOOP"));
            }
            ready.await();
            follow(view, s.imap("NOOP"));
            var out = new TreeMap<Integer, String>();
            for (var l : s.imap("FETCH 1:* (UID FLAGS)")) if (l.startsWith("* ")) out.put(Integer.parseInt(l.replaceAll(".*UID (\\d+).*", "$1")), l.replaceAll(".*FLAGS \\((.*?)\\).*", "$1"));
            assertThat(out).hasSize(view.size());
            return out;
          }
        }));
      }
      for (var x : tasks) views.add(x.get());
    }
    var truth = new TreeMap<Integer, String>();
    t.app.db.list("SELECT uid, flags FROM messages WHERE folder = ?", r -> truth.put(r.getInt(1), String.join(" ", Db.strings(r, "flags"))), folder);
    assertThat(truth).isNotEmpty();
    assertThat(views).allSatisfy(v -> assertThat(v).isEqualTo(truth));
  }
  /** Ce qu'un logiciel retient des annonces : combien de messages, et lesquels s'en vont. */
  private static void follow(List<String> view, List<String> lines) {
    for (var l : lines) {
      if (l.matches("\\* \\d+ EXISTS")) { int n = Integer.parseInt(l.split(" ")[1]); assertThat(n).isGreaterThanOrEqualTo(view.size()); while (view.size() < n) view.add(""); }
      if (l.matches("\\* \\d+ EXPUNGE")) view.remove(Integer.parseInt(l.split(" ")[1]) - 1);
    }
    assertThat(lines.getLast()).as(lines.toString()).matches("t (OK|NO \\[EXPUNGEISSUED\\]).*");
  }

  @Test void unGrosMessageEstLuParMorceaux() throws Exception {
    var body = "0123456789".repeat(100_000);
    var raw = ("Subject: Gros\r\n\r\n" + body).getBytes(StandardCharsets.US_ASCII);
    long folder = t.app.mailbox.createFolder(t.ada, "Gros");
    t.app.mailbox.change(t.ada, (tx, v) -> Mailbox.place(tx, v, t.ada, folder, Mailbox.store(tx, raw, null), List.of(), java.time.Instant.now()));
    try (var s = open("ada", password)) {
      s.imap("SELECT Gros");
      assertThat(s.imap("FETCH 1 BODY.PEEK[TEXT]<999995.50>")).contains("* 1 FETCH (BODY[TEXT]<999995> {5}", "56789)");
      assertThat(s.imap("FETCH 1 BODY.PEEK[TEXT]<9999999.50>")).contains("* 1 FETCH (BODY[TEXT]<9999999> {0}");
    }
  }
}
