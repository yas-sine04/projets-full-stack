package fr.pli;

import static fr.pli.TestServer.until;
import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class WebTest {
  static TestServer t;
  static TestServer.Browser ada, bob;
  @BeforeAll static void start() throws Exception { t = new TestServer(); ada = t.signIn("ada"); bob = t.signIn("bob"); }
  @AfterAll static void stop() { t.close(); }
  private static List<String> found(TestServer.Browser b, String query) throws Exception { var out = new ArrayList<String>(); b.json("GET", "threads?" + query, null).path("threads").forEach(x -> out.add(x.path("subject").asText())); return out; }
  private static String q(String s) { return "q=" + java.net.URLEncoder.encode(s, StandardCharsets.UTF_8); }

  @Test void lesPortesSontFermees() throws Exception {
    var nobody = t.new Browser();
    for (var path : List.of("folders", "threads?q=x", "settings", "events", "admin/accounts", "messages/1/source")) assertThat(nobody.call("GET", path, null).statusCode()).as(path).isEqualTo(401);
    for (var path : List.of("admin/accounts", "admin/queue", "admin/domains")) assertThat(bob.call("GET", path, null).statusCode()).as(path).isEqualTo(403);
    // Ce qu'un formulaire d'un autre site saurait envoyer.
    for (var type : List.of("text/plain", "application/x-www-form-urlencoded", "multipart/form-data; boundary=x")) assertThat(ada.call("POST", "folders", "{\"name\":\"x\"}", "Content-Type", type).statusCode()).isEqualTo(415);
    assertThat(nobody.call("POST", "session", "{\"email\":\"ada@ici.example\",\"password\":\"faux\"}").statusCode()).isEqualTo(401);
  }

  @Test void personneNeLitLeCourrierDUnAutre() throws Exception {
    t.arrive("zoe@ailleurs.example", "ada@ici.example", "Confidentiel");
    long id = t.app.db.one("SELECT m.id FROM messages m JOIN contents c ON c.id = m.content WHERE c.subject = 'Confidentiel'", r -> r.getLong(1)), thread = t.app.db.one("SELECT thread FROM messages WHERE id = ?", r -> r.getLong(1), id), folder = ada.folder("inbox");
    for (var path : List.of("messages/" + id, "messages/" + id + "/source", "messages/" + id + "/html", "messages/" + id + "/parts/0", "threads/" + thread, "threads?folder=" + folder)) assertThat(bob.call("GET", path, null).statusCode()).as(path).isEqualTo(404);
    bob.json("POST", "threads/actions", "{\"action\":\"star\",\"threads\":[" + thread + "],\"messages\":[" + id + "]}");
    assertThat(bob.call("POST", "send", "{\"to\":\"bob@ici.example\",\"text\":\"x\",\"attachments\":[{\"message\":" + id + ",\"part\":\"0\"}]}").statusCode()).isEqualTo(404);
    assertThat(bob.call("POST", "send", "{\"to\":\"bob@ici.example\",\"text\":\"x\",\"from\":\"ada@ici.example\"}").statusCode()).isEqualTo(403);
    assertThat(bob.call("POST", "threads/actions", "{\"action\":\"restore\",\"moved\":[{\"id\":" + id + ",\"folder\":" + bob.folder("inbox") + "}]}").statusCode()).isEqualTo(200);
    assertThat(ada.json("GET", "messages/" + id, null).path("starred").asBoolean()).isFalse();
    assertThat(found(ada, "folder=" + folder)).contains("Confidentiel");
  }

  @Test void laConversationSuitLesReponsesEtLesDeplacements() throws Exception {
    t.arrive("zoe@ailleurs.example", "ada@ici.example", "Projet");
    var first = ada.json("GET", "threads?folder=" + ada.folder("inbox") + "&", null).path("threads").get(0);
    long thread = first.path("id").asLong(), message = ada.json("GET", "threads/" + thread, null).path("messages").get(0).path("id").asLong();
    var sent = ada.json("POST", "send", "{\"to\":\"zoe@ailleurs.example\",\"subject\":\"Re: Projet\",\"text\":\"D'accord\",\"replyTo\":" + message + "}");
    assertThat(sent.path("undoSeconds").asInt()).isEqualTo(10);
    assertThat(ada.json("GET", "threads/" + thread, null).path("messages")).hasSize(2);
    // Archiver range ce qui a été reçu, pas ce qui a été envoyé.
    var moved = ada.json("POST", "threads/actions", "{\"action\":\"move\",\"to\":" + ada.folder("archive") + ",\"threads\":[" + thread + "]}").path("moved");
    assertThat(moved).hasSize(1);
    assertThat(t.subjects(t.ada, "sent")).contains("Re: Projet");
    assertThat(found(ada, "folder=" + ada.folder("inbox"))).doesNotContain("Projet");
    ada.json("POST", "threads/actions", "{\"action\":\"restore\",\"moved\":" + moved + "}");
    assertThat(found(ada, "folder=" + ada.folder("inbox"))).contains("Projet");
  }

  @Test void unEnvoiSAnnuleUnBrouillonNePartQuUneFois() throws Exception {
    var draft = ada.json("POST", "drafts", "{\"to\":\"\",\"subject\":\"Brouillon\",\"text\":\"a\"}").path("id").asLong();
    draft = ada.json("POST", "drafts", "{\"to\":\"x@ailleurs.example\",\"subject\":\"Brouillon\",\"text\":\"b\",\"draft\":" + draft + "}").path("id").asLong();
    assertThat(t.subjects(t.ada, "drafts")).filteredOn("Brouillon"::equals).hasSize(1);
    var body = "{\"to\":\"x@ailleurs.example\",\"subject\":\"Brouillon\",\"text\":\"b\",\"draft\":" + draft + "}";
    long id = ada.json("POST", "send", body).path("id").asLong();
    assertThat(ada.call("POST", "send", body).statusCode()).isEqualTo(409);
    assertThat(ada.call("POST", "drafts", body).statusCode()).isEqualTo(409);
    ada.json("POST", "send/" + id + "/undo", "{}");
    assertThat(t.subjects(t.ada, "drafts")).contains("Brouillon");
    assertThat(ada.call("POST", "send/" + id + "/undo", "{}").statusCode()).isEqualTo(409);
    id = ada.json("POST", "send", "{\"to\":\"x@ailleurs.example\",\"subject\":\"Brouillon\",\"text\":\"b\",\"draft\":" + id + "}").path("id").asLong();
    assertThat(t.neighbour.got).noneMatch(g -> g.data().contains("Brouillon"));
    t.clock.forward(Duration.ofSeconds(11));
    until(() -> t.neighbour.got.stream().anyMatch(g -> g.data().contains("Brouillon")));
    assertThat(ada.call("POST", "send/" + id + "/undo", "{}").statusCode()).isEqualTo(409);
  }

  @Test void laRecherche() throws Exception {
    t.arrive("claire@ailleurs.example", "bob@ici.example", "Réunion d'été", "Date: Mon, 1 Jun 2026 10:00:00 +0200");
    t.arrive("denis@ailleurs.example", "bob@ici.example", "Compte rendu");
    for (var s : List.of("reunion", "RÉUN", "été", "de:claire", "de:claire réunion", "\"réunion d'été\"", "à:bob sujet:reunion", "dans:reception reun", "ailleurs.example reunion", "réunion -", "claire@ailleurs.example")) assertThat(found(bob, q(s))).as(s).containsExactly("Réunion d'été");
    for (var s : List.of("de:denis reunion", "avec:piece reunion", "avant:2020-01-01", "\"été réunion\"", "est:suivi")) assertThat(found(bob, q(s))).as(s).isEmpty();
    assertThat(found(bob, q("est:nonlu"))).contains("Réunion d'été", "Compte rendu");
    for (var s : List.of("'; DROP TABLE messages; --", "a & | ! ( ) :*", "de:%", "\\", "\"", "<->", "a'b\\'c")) bob.json("GET", "threads?" + q(s), null);
    assertThat(bob.call("GET", "threads?" + q("avant:hier"), null).statusCode()).isEqualTo(400);
  }

  @Test void lesPagesSeSuiventSansTrouNiDoublon() throws Exception {
    long folder = t.app.mailbox.createFolder(t.bob, "Pages");
    var same = java.time.Instant.parse("2026-01-01T00:00:00Z");
    for (int i = 0; i < 120; i++) { var raw = ("Subject: p" + i + "\r\n\r\nx").getBytes(); int k = i; t.app.mailbox.change(t.bob, (tx, v) -> fr.pli.mail.Mailbox.place(tx, v, t.bob, folder, fr.pli.mail.Mailbox.store(tx, raw, null), List.of(), same.plusSeconds(k / 40))); }
    var seen = new ArrayList<String>();
    for (var next = ""; next != null; ) { var page = bob.json("GET", "threads?folder=" + folder + next, null); page.path("threads").forEach(x -> seen.add(x.path("subject").asText())); next = page.path("next").isNull() ? null : "&before=" + java.net.URLEncoder.encode(page.path("next").asText(), StandardCharsets.UTF_8); }
    assertThat(seen).hasSize(120).doesNotHaveDuplicates();
  }

  @Test void leMessageHtmlEstEnferme() throws Exception {
    t.arrive("piege@ailleurs.example", "bob@ici.example", "Piège", "Content-Type: multipart/related; boundary=b", "", "--b", "Content-Type: text/html", "", "<p onclick=x>Salut</p><script>alert(1)</script><img src=http://x.example/i.png><img src=cid:i>", "--b", "Content-Type: image/svg+xml", "Content-ID: <i>", "", "<svg onload=alert(1)>", "--b--");
    long id = t.app.db.one("SELECT m.id FROM messages m JOIN contents c ON c.id = m.content WHERE c.subject = 'Piège'", r -> r.getLong(1));
    var page = bob.call("GET", "messages/" + id + "/html", null);
    assertThat(page.headers().firstValue("Content-Security-Policy")).get().asString().contains("default-src 'none'", "sandbox").doesNotContain("script", "http:");
    assertThat(page.body()).contains("<p>Salut</p>").doesNotContain("alert", "x.example", "onclick");
    assertThat(bob.json("GET", "messages/" + id, null).path("remote").asBoolean()).isTrue();
    // Une pièce jointe n'est jamais une page de notre site.
    var part = bob.call("GET", "messages/" + id + "/parts/2?show=1", null);
    assertThat(part.headers().firstValue("Content-Type")).contains("application/octet-stream");
    assertThat(part.headers().firstValue("Content-Disposition")).get().asString().startsWith("attachment");
  }

  @Test void lesPagesOuvertesSontPrevenues() throws Exception {
    var lines = new CopyOnWriteArrayList<String>();
    var stream = bob.http.sendAsync(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + t.app.httpPort() + "/api/events")).build(), HttpResponse.BodyHandlers.fromLineSubscriber(new java.util.concurrent.Flow.Subscriber<String>() {
      @Override public void onSubscribe(java.util.concurrent.Flow.Subscription s) { s.request(Long.MAX_VALUE); }
      @Override public void onNext(String l) { lines.add(l); }
      @Override public void onError(Throwable e) { /* fermé */ }
      @Override public void onComplete() { /* fini */ }
    }));
    until(() -> lines.contains("retry: 3000"));
    try (var other = t.start()) {
      // Le changement vient d'un autre serveur, sur la même base.
      long folder = other.mailbox.createFolder(t.bob, "Vu d'ailleurs");
      until(() -> lines.contains("data: change"));
      assertThat(bob.folder("Vu d'ailleurs")).isEqualTo(folder);
    }
    stream.cancel(true);
  }

  @Test void changerDeMotDePasseFermeLesAutresSessions() throws Exception {
    t.app.accounts.create("cleo@ici.example", "Cléo", TestServer.PASSWORD, false);
    TestServer.Browser here = t.signIn("cleo"), there = t.signIn("cleo");
    assertThat(here.call("PUT", "settings/password", "{\"current\":\"faux\",\"password\":\"un-autre-mot-de-passe\"}").statusCode()).isEqualTo(400);
    here.json("PUT", "settings/password", "{\"current\":\"" + TestServer.PASSWORD + "\",\"password\":\"un-autre-mot-de-passe\"}");
    assertThat(here.call("GET", "folders", null).statusCode()).isEqualTo(200);
    assertThat(there.call("GET", "folders", null).statusCode()).isEqualTo(401);
  }

  @Test void lAdministration() throws Exception {
    assertThat(ada.call("POST", "admin/accounts", "{\"email\":\"dan@pas-ici.example\",\"name\":\"Dan\",\"password\":\"un-bon-mot-de-passe\"}").statusCode()).isEqualTo(400);
    long dan = ada.json("POST", "admin/accounts", "{\"email\":\"dan@ici.example\",\"name\":\"Dan\",\"password\":\"un-bon-mot-de-passe\"}").path("id").asLong();
    ada.json("POST", "admin/aliases", "{\"address\":\"contact@ici.example\",\"account\":" + dan + "}");
    assertThat(ada.call("POST", "admin/accounts", "{\"email\":\"contact@ici.example\",\"name\":\"X\",\"password\":\"un-bon-mot-de-passe\"}").statusCode()).isEqualTo(409);
    assertThat(t.arrive("zoe@ailleurs.example", "contact@ici.example", "Par l'alias")).startsWith("250");
    assertThat(t.subjects(dan, "inbox")).containsExactly("Par l'alias");
    var dns = ada.json("GET", "admin/domains/ici.example/dns", null);
    assertThat(dns).extracting(r -> r.path("state").asText()).containsExactly("missing", "missing", "missing", "missing");
    dns.forEach(r -> t.zone.add(r.path("name").asText(), r.path("type").asText(), r.path("value").asText().replaceAll("\\.$", "")));
    assertThat(ada.json("GET", "admin/domains/ici.example/dns", null)).extracting(r -> r.path("state").asText()).containsExactly("ok", "ok", "ok", "ok");
    ada.json("DELETE", "admin/accounts/" + dan, "{}");
    assertThat(t.arrive("zoe@ailleurs.example", "contact@ici.example", "Trop tard")).startsWith("550");
    assertThat(ada.call("DELETE", "admin/accounts/" + t.ada, "{}").statusCode()).isEqualTo(409);
  }
}
