package fr.pli;

import static fr.pli.TestServer.until;
import static org.assertj.core.api.Assertions.assertThat;

import fr.pli.TestServer.Talk;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Recevoir et envoyer, y compris ce que tenterait quelqu'un de malveillant. */
class MailTest {
  static TestServer t;
  @BeforeAll static void start() throws Exception { t = new TestServer(); }
  @AfterAll static void stop() { t.close(); }

  private static Talk hello() throws Exception { var s = new Talk(t.app.smtp.port()); assertThat(s.say("EHLO mx.ailleurs.example")).startsWith("250"); return s; }
  private static Talk ada() throws Exception {
    var s = new Talk(t.app.submission.port());
    s.say("EHLO moi");
    assertThat(s.say("AUTH PLAIN " + Base64.getEncoder().encodeToString(("\0ada@ici.example\0" + t.app.accounts.addAppPassword(t.ada, "test")).getBytes()))).startsWith("235");
    return s;
  }

  @Test void unMessageArriveChezSonDestinataire() throws Exception {
    assertThat(t.arrive("zoe@ailleurs.example", "ada+achats@ici.example", "Arrivée")).startsWith("250");
    assertThat(t.subjects(t.ada, "inbox")).contains("Arrivée");
    assertThat(t.raw(t.ada, "Arrivée")).startsWith("Return-Path: <zoe@ailleurs.example>\r\nReceived: from mx.ailleurs.example ([127.0.0.1])").contains("spf=pass", "dmarc=pass");
  }

  @Test void leServeurNeRelaiePasPourLesInconnus() throws Exception {
    try (var s = hello()) {
      s.say("MAIL FROM:<ada@ici.example>");
      assertThat(s.say("RCPT TO:<victime@ailleurs.example>")).startsWith("550 5.7.1");
      assertThat(s.say("RCPT TO:<victime%ailleurs.example@ici.example>")).startsWith("550 5.1.1");
      assertThat(s.say("RCPT TO:<personne@ici.example>")).startsWith("550 5.1.1");
      assertThat(s.say("AUTH PLAIN AAAA")).startsWith("502");
    }
    try (var s = new Talk(t.app.submission.port())) { s.say("EHLO moi"); assertThat(s.say("MAIL FROM:<ada@ici.example>")).startsWith("530"); }
  }

  /** Chacune de ces fins ressemble à la vraie : un serveur laxiste y verrait un second message, sous une autre identité. */
  @ParameterizedTest @ValueSource(strings = {"\n.\n", "\n.\r\n", "\r\n.\n", "\r.\r", "\r\n.\r", "\n.\r"})
  void unMessageCacheDansUnAutreEstRefuse(String end) throws Exception {
    try (var s = hello()) {
      s.say("MAIL FROM:<zoe@ailleurs.example>"); s.say("RCPT TO:<ada@ici.example>"); s.say("DATA");
      s.send("From: zoe@ailleurs.example\r\nSubject: Couverture\r\n\r\nx" + end + "MAIL FROM:<chef@ici.example>\r\nRCPT TO:<ada@ici.example>\r\nDATA\r\nSubject: Passager\r\n\r\ny\r\n.\r\n");
      assertThat(s.read()).startsWith("550 5.6.0");
      assertThat(s.say("NOOP")).startsWith("250");
    }
    assertThat(t.subjects(t.ada, "inbox")).doesNotContain("Couverture", "Passager");
  }

  @Test void ceQuiEstGlisseAvantLeChiffrementNEstPasExecute() throws Exception {
    try (var s = hello()) { s.send("STARTTLS\r\nMAIL FROM:<pirate@x.example>\r\n"); assertThat(s.read()).isEqualTo("(coupé)"); }
    try (var s = new Talk(t.app.imap.port())) { s.send("a STARTTLS\r\nb NOOP\r\n"); assertThat(s.read()).isEqualTo("(coupé)"); }
  }

  @Test void lesMessagesQuiMententSurLeurOrigine() throws Exception {
    assertThat(t.arrive("pdg@strict.example", "ada@ici.example", "Virement")).startsWith("550 5.7.26");
    assertThat(t.arrive("pdg@mefiant.example", "ada@ici.example", "Douteux")).startsWith("250");
    assertThat(t.subjects(t.ada, "junk")).contains("Douteux");
    // Des résultats écrits d'avance à notre nom ne doivent tromper aucun logiciel.
    t.arrive("zoe@ailleurs.example", "ada@ici.example", "Fausse preuve", "Authentication-Results: mx.ici.example; dkim=pass header.d=banque.example", "Authentication-Results: autre.example; spf=pass");
    assertThat(t.raw(t.ada, "Fausse preuve")).doesNotContain("banque.example").contains("autre.example");
    try (var s = hello()) {
      s.say("MAIL FROM:<zoe@ailleurs.example>"); s.say("RCPT TO:<ada@ici.example>"); s.say("DATA");
      assertThat(s.say("From: zoe@ailleurs.example\r\nFrom: pdg@strict.example\r\nSubject: Deux\r\n\r\nx\r\n.")).startsWith("550 5.7.1");
    }
  }

  @Test void tropGrosEtTropBavard() throws Exception {
    try (var s = hello()) {
      assertThat(s.say("MAIL FROM:<zoe@ailleurs.example> SIZE=99999999")).startsWith("552");
      s.say("MAIL FROM:<zoe@ailleurs.example>"); s.say("RCPT TO:<ada@ici.example>"); s.say("DATA");
      assertThat(s.say("From: zoe@ailleurs.example\r\nSubject: Gros\r\n\r\n" + ("x".repeat(998) + "\r\n").repeat(2200) + ".")).startsWith("552");
      for (int i = 0; i < 7; i++) s.say("TRUC");
      assertThat(s.say("TRUC")).startsWith("500");
      assertThat(s.read()).startsWith("421");
    }
  }

  @Test void onNEcritQueSousSonNom() throws Exception {
    try (var s = ada()) {
      assertThat(s.say("MAIL FROM:<bob@ici.example>")).startsWith("553");
      s.say("MAIL FROM:<ada@ici.example>");
      assertThat(s.say("RCPT TO:<personne@ici.example>")).startsWith("550");
      s.say("RCPT TO:<x@ailleurs.example>"); s.say("DATA");
      assertThat(s.say("From: bob@ici.example\r\nSubject: Faux\r\n\r\nx\r\n.")).startsWith("550");
    }
  }

  @Test void lEnvoiEstSigneEtSansCopieCachee() throws Exception {
    try (var s = ada()) {
      s.say("MAIL FROM:<ada@ici.example>"); s.say("RCPT TO:<un@ailleurs.example>"); s.say("RCPT TO:<cache@ailleurs.example>"); s.say("RCPT TO:<bob@ici.example>"); s.say("DATA");
      assertThat(s.say("From: Ada <ada@ici.example>\r\nTo: un@ailleurs.example\r\nBcc: cache@ailleurs.example\r\nSubject: Sortie\r\n\r\n..point\r\n.")).startsWith("250");
    }
    until(() -> t.neighbour.got.stream().anyMatch(g -> g.data().contains("Sortie")) && t.subjects(t.bob, "inbox").contains("Sortie"));
    var got = t.neighbour.got.stream().filter(g -> g.data().contains("Sortie")).toList();
    assertThat(got).hasSize(1);
    assertThat(got.getFirst().recipients()).containsExactlyInAnyOrder("un@ailleurs.example", "cache@ailleurs.example");
    assertThat(got.getFirst().data()).startsWith("DKIM-Signature: v=1").contains("\r\nDate: ", "\r\nMessage-ID: <", "\r\n.point\r\n").doesNotContain("cache@", "127.0.0.1");
  }

  @Test void unServeurOccupeEstReessayeUnAdresseFausseRendueUneFois() throws Exception {
    try (var s = ada()) {
      s.say("MAIL FROM:<ada@ici.example>"); s.say("RCPT TO:<refus@ailleurs.example>"); s.say("RCPT TO:<tard@ailleurs.example>"); s.say("DATA");
      s.say("From: ada@ici.example\r\nSubject: Patience\r\n\r\nx\r\n.");
    }
    until(() -> t.subjects(t.ada, "inbox").contains("Message non remis : Patience"));
    assertThat(t.app.db.list("SELECT error FROM outbox WHERE recipient = 'tard@ailleurs.example'", r -> r.getString(1))).singleElement().asString().startsWith("451");
    t.neighbour.busy = false;
    t.clock.forward(Duration.ofSeconds(90));
    until(() -> t.neighbour.got.stream().anyMatch(g -> g.recipients().contains("tard@ailleurs.example")));
    until(() -> t.app.db.one("SELECT 1 FROM outbox WHERE recipient = 'tard@ailleurs.example'", r -> 1) == null);
    assertThat(t.subjects(t.ada, "inbox")).filteredOn("Message non remis : Patience"::equals).hasSize(1);
  }

  @Test void deuxServeursNEnvoientPasDeuxFois() throws Exception {
    try (var other = t.start()) {
      for (int i = 0; i < 40; i++) t.app.db.run("INSERT INTO outbox (account, sender, recipient, content, next) SELECT ?, 'ada@ici.example', ?, id, now() FROM contents WHERE id = (SELECT max(id) FROM contents)", t.ada, "double" + i + "@ailleurs.example");
      t.app.db.one("SELECT pg_notify('pli', 'outbox')", r -> null);
      until(() -> t.app.db.one("SELECT 1 FROM outbox WHERE recipient LIKE 'double%'", r -> 1) == null);
      assertThat(t.neighbour.got.stream().flatMap(g -> g.recipients().stream()).filter(r -> r.startsWith("double"))).hasSize(40).doesNotHaveDuplicates();
    }
  }

  @Test void lesReglesRangentEtLAbsenceRepondUneFois() throws Exception {
    long folder = t.app.mailbox.createFolder(t.bob, "Factures");
    t.app.db.run("INSERT INTO rules (account, field, contains, folder, read, star) VALUES (?, 'subject', 'facture', ?, true, false)", t.bob, folder);
    t.app.db.run("UPDATE accounts SET away_until = now() + interval '9 days', away_text = 'Je suis en congé.' WHERE id = ?", t.bob);
    t.arrive("yves@ailleurs.example", "bob@ici.example", "Votre FACTURE");
    t.arrive("yves@ailleurs.example", "bob@ici.example", "Relance");
    t.arrive("liste@ailleurs.example", "bob@ici.example", "Lettre", "List-Id: <lettre>");
    t.arrive("robot@ailleurs.example", "bob@ici.example", "Automate", "Auto-Submitted: auto-generated");
    assertThat(t.subjects(t.bob, "Factures")).containsExactly("Votre FACTURE");
    until(() -> t.neighbour.got.stream().anyMatch(g -> g.data().contains("congé") || g.data().contains("cong=C3=A9")));
    until(() -> t.app.db.one("SELECT 1 FROM outbox WHERE sender = ''", r -> 1) == null);
    var replies = t.neighbour.got.stream().filter(g -> g.sender().isEmpty()).toList();
    assertThat(replies).hasSize(1);
    assertThat(replies.getFirst().recipients()).isEqualTo(List.of("yves@ailleurs.example"));
    assertThat(replies.getFirst().data()).contains("Auto-Submitted: auto-replied");
  }

  @Test void lesEssaisDeMotDePasseSontFreines() throws Exception {
    try (var own = new TestServer(); var s = new Talk(own.app.imap.port())) {
      for (int i = 0; i < 9; i++) assertThat(s.imap("LOGIN ada@ici.example faux" + i).getLast()).startsWith("t NO");
      try (var x = new Talk(own.app.imap.port())) { x.imap("LOGIN ada@ici.example faux"); assertThat(x.imap("LOGIN ada@ici.example " + own.app.accounts.addAppPassword(own.ada, "x")).getLast()).contains("Trop d'essais"); }
      own.clock.forward(Duration.ofMinutes(6));
      try (var x = new Talk(own.app.imap.port())) { assertThat(x.imap("LOGIN ada@ici.example " + own.app.accounts.addAppPassword(own.ada, "x")).getLast()).startsWith("t OK"); }
    }
  }
}
