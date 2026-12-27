package fr.pli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.fasterxml.jackson.databind.ObjectMapper;
import fr.pli.imap.Shape;
import fr.pli.mime.Address;
import fr.pli.mime.Composer;
import fr.pli.mime.Html;
import fr.pli.mime.Message;
import fr.pli.mime.Part;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MimeTest {
  private static Message message(String s) { return new Message(s.replace("\n", "\r\n").getBytes(StandardCharsets.UTF_8)); }

  /** Des messages tordus sur lesquels Dovecot a dit la même chose que nous (juge/jeux.py). */
  @Test void lesStructuresSontCellesDeDovecot() throws Exception {
    var all = new ObjectMapper().readTree(getClass().getResourceAsStream("/structures.json"));
    assertThat(all.size()).isGreaterThanOrEqualTo(30);
    for (var c : all) {
      var p = Part.parse(Base64.getDecoder().decode(c.path("message").asText()));
      assertThat(Shape.envelope(p)).isEqualTo(c.path("envelope").asText());
      assertThat(Shape.structure(p, true)).isEqualTo(c.path("structure").asText());
    }
  }

  @Test void lesAdresses() {
    assertThat(Address.list("J. P. Dupont <jp@x.fr>, \"Petit, Jean\" <j@x.fr>, seul@x.fr (Le Seul), =?utf-8?Q?=C3=89lodie?= <e@x.fr>, amis: a@x.fr, b@x.fr;, <@relais.fr:vieux@x.fr>"))
        .extracting(Address::name, Address::email).containsExactly(tuple("J. P. Dupont", "jp@x.fr"), tuple("Petit, Jean", "j@x.fr"), tuple("Le Seul", "seul@x.fr"), tuple("Élodie", "e@x.fr"), tuple(null, "a@x.fr"), tuple(null, "b@x.fr"), tuple(null, "vieux@x.fr"));
  }

  @Test void leNomDUnePieceJointeNeSortPasDeSonDossier() {
    assertThat(message("Content-Type: application/x; name=x\nContent-Disposition: attachment; filename=\"../../etc/passwd\"\n\nx").root.filename()).isEqualTo("passwd");
    assertThat(message("Content-Disposition: attachment; filename*0*=utf-8''%C3%A9t; filename*1=\"e.pdf\"\n\nx").root.filename()).isEqualTo("éte.pdf");
    // Un caractère qui retourne l'écriture ferait lire « exe » comme « txt ».
    assertThat(message("Content-Disposition: attachment; filename*=utf-8''fac%E2%80%AEtxt.exe\n\nx").root.filename()).isEqualTo("factxt.exe");
  }

  @Test void laFinDeLigneAppartientALaSeparation() {
    var p = message("Content-Type: multipart/mixed; boundary=a\n\n--a\nContent-Type: multipart/mixed; boundary=ab\n\n--ab\n\nun\n--ab--\n--a\n\ndeux\n--a--\n").root;
    assertThat(p.children).hasSize(2);
    assertThat(new String(p.find("1.1").content())).isEqualTo("un");
    assertThat(new String(p.find("2").content())).isEqualTo("deux");
  }

  @Test void unMessagePiegeNeFaitPasTomberLeServeur() {
    var deep = new StringBuilder();
    for (int i = 0; i < 5000; i++) deep.append("Content-Type: multipart/mixed; boundary=b").append(i).append("\n\n--b").append(i).append("\n");
    assertThat(message(deep.toString()).subject()).isEmpty();
    assertThat(message("Content-Type: multipart/mixed; boundary=b\n\n" + "--b\n\nx\n".repeat(100_000)).root.children.size()).isLessThan(3000);
    assertThat(Html.clean("<div>".repeat(50_000) + "x", false, Map.of()).html()).contains("x");
    assertThat(message("Content-Type: message/rfc822\n\n".repeat(3000)).root).isNotNull();
  }

  @ParameterizedTest @ValueSource(strings = {
      "<script>alert(1)</script>", "<img src=x onerror=alert(1)>", "<svg><script>alert(1)</script></svg>", "<a href=\"javascript:alert(1)\">x</a>", "<a href=\" java\nscript:alert(1)\">x</a>", "<iframe src=//x></iframe>", "<form action=//x><input name=password></form>",
      "<math><mtext><table><mglyph><style><img src=x onerror=alert(1)>", "<noscript><p title=\"</noscript><img src=x onerror=alert(1)>\">", "<base href=//x>", "<meta http-equiv=refresh content='0;url=//x'>", "<link rel=stylesheet href=//x>", "<style>@import '//x'</style>",
      "<div style=\"background:url(//x)\">", "<div style=\"background-image:u\\72l(//x)\">", "<div style=\"position:fixed;top:0\">", "<object data=//x></object>", "<a href=\"data:text/html,<script>alert(1)</script>\">x</a>", "<img src=\"data:image/svg+xml;base64,PHN2Zz4=\">", "<table background=//x><tr><td background=//x>a", "<video poster=//x><source src=//x>", "<xmp><img src=x onerror=alert(1)></xmp>", "<img srcset=\"//x 1x\">"})
  void leHtmlHostileEstDesarme(String html) {
    var clean = Html.clean(html, false, Map.of()).html().toLowerCase();
    assertThat(clean).doesNotContain("<script", "onerror=", "javascript:", "<iframe", "<form", "<input", "<svg", "<base", "<meta", "<link", "<style", "url(", "\\72", "position", "//x", "<object", "data:text", "svg+xml");
  }

  @Test void lesImagesDInternetAttendentUnAccord() {
    var html = "<img src=\"https://x.example/a.png\" alt=\"Logo\"><img src=\"cid:b\"><p>oui</p>";
    assertThat(Html.clean(html, false, Map.of("b", "/b"))).satisfies(c -> { assertThat(c.remote()).isTrue(); assertThat(c.html()).doesNotContain("x.example").contains("alt=\"Logo\"", "src=\"/b\""); });
    assertThat(Html.clean(html, true, Map.of()).html()).contains("https://x.example/a.png");
  }

  /** Ce que nous écrivons, relu par une autre bibliothèque. */
  @Test void leMessageComposeEstRelu() throws Exception {
    var text = "Bonjour Élodie,\n\n.\n.point\nFrom moi\nespaces  à la fin  \n" + "très long ".repeat(60) + "🎉";
    var data = new byte[1000];
    for (int i = 0; i < data.length; i++) data[i] = (byte) i;
    var raw = new Composer().date(Instant.parse("2026-03-01T10:00:00Z")).addresses("From", Address.list("\"Zoé \\\"Z\\\" <x>\" <zoe@x.fr>")).header("To", "a@x.fr\r\nBcc: pirate@x.fr").subject("Été 🎉 ".repeat(20)).header("Message-ID", "<1@x>").text(text)
        .file(new Composer.File("été \"1\".bin", "application/x-test", data)).file(new Composer.File("page.html", "multipart/mixed; boundary=x", new byte[] {1})).build();
    var m = new MimeMessage(Session.getInstance(new Properties()), new ByteArrayInputStream(raw));
    assertThat(m.getSubject()).isEqualTo("Été 🎉 ".repeat(20).strip());
    assertThat(((jakarta.mail.internet.InternetAddress) m.getFrom()[0]).getPersonal()).isEqualTo("Zoé \"Z\" <x>");
    assertThat(m.getHeader("Bcc")).isNull();
    var parts = (MimeMultipart) m.getContent();
    assertThat(((String) parts.getBodyPart(0).getContent()).replace("\r\n", "\n").stripTrailing()).isEqualTo(text);
    assertThat(parts.getBodyPart(1).getInputStream().readAllBytes()).isEqualTo(data);
    assertThat(new Message(raw).attachments).extracting(Part::filename).containsExactly("été \"1\".bin", "page.html");
    assertThat(new String(raw, StandardCharsets.UTF_8).lines().mapToInt(String::length).max().orElse(0)).isLessThanOrEqualTo(78);
  }

  @Test void leTexteEstLisibleQuelQueSoitLeJeuDeCaracteres() {
    assertThat(new Message("Content-Type: text/plain; charset=iso-8859-1\r\nContent-Transfer-Encoding: quoted-printable\r\n\r\n=80 =E9t=\r\n=E9".getBytes()).readable()).isEqualTo("€ été");
    assertThat(message("Content-Type: text/plain\n\nété").readable()).isEqualTo("été");
    assertThat(message("Content-Type: text/html\n\n<style>p{}</style><p>Un</p><p>Deux&nbsp;trois</p>").readable()).isEqualTo("Un\n\nDeux trois");
    assertThat(List.of(message("Subject: =?utf-8?B?w4k=?= =?utf-8?Q?t=C3=A9?= =?truc?Q?x?=\n\n").subject())).first().asString().startsWith("Été");
  }
}
