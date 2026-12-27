package fr.pli.trust;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class DkimTest {
  private static final Instant NOW = Instant.now();
  private static List<Dkim.Result> results(String raw, Dns dns) { return Dkim.verify(raw.getBytes(StandardCharsets.ISO_8859_1), dns, NOW).stream().map(Dkim.Check::result).toList(); }

  /** RSA et Ed25519, les quatre façons de normaliser (juge/jeux.py). */
  @Test void lesSignaturesDeDkimpySontAcceptees() throws Exception {
    var all = new ObjectMapper().readTree(getClass().getResourceAsStream("/signatures.json"));
    var zone = new Zone();
    all.path("zone").properties().forEach(e -> zone.add(e.getKey(), "TXT", e.getValue().asText()));
    for (var m : all.path("messages")) {
      var raw = new String(Base64.getDecoder().decode(m.asText()), StandardCharsets.ISO_8859_1);
      assertThat(results(raw, zone)).containsExactly(Dkim.Result.PASS);
      assertThat(results(raw.replaceFirst("From:", "From: x"), zone)).containsExactly(Dkim.Result.FAIL);
      assertThat(results(raw + "ajout\r\n", zone)).containsExactly(Dkim.Result.FAIL);
      assertThat(results(raw, new Zone())).containsExactly(Dkim.Result.PERMERROR);
      assertThat(results(raw, new Zone().add("rsa._domainkey.exemple.fr", "TIMEOUT", "").add("ed._domainkey.exemple.fr", "TIMEOUT", ""))).containsExactly(Dkim.Result.TEMPERROR);
    }
  }

  @Test void notreSignatureResisteAuxAjouts() throws Exception {
    var g = KeyPairGenerator.getInstance("RSA");
    g.initialize(2048);
    var pair = g.generateKeyPair();
    var zone = new Zone().add("pli._domainkey.ici.example", "TXT", "v=DKIM1; k=rsa; p=" + Base64.getEncoder().encodeToString(pair.getPublic().getEncoded()));
    var raw = new String(Dkim.sign("From: a@ici.example\r\nTo: b@x.fr\r\nSubject: Oui\r\n\r\nBonjour\r\n".getBytes(), "ici.example", "pli", pair.getPrivate(), NOW), StandardCharsets.ISO_8859_1);
    assertThat(results(raw, zone)).containsExactly(Dkim.Result.PASS);
    assertThat(results("X-Relais: oui\r\n" + raw, zone)).containsExactly(Dkim.Result.PASS);
    assertThat(results("From: pirate@x.fr\r\n" + raw, zone)).containsExactly(Dkim.Result.FAIL);
    assertThat(results("Subject: Non\r\n" + raw, zone)).containsExactly(Dkim.Result.FAIL);
    // « Seulement les 9 premiers octets » : laisserait ajouter n'importe quoi dessous.
    assertThat(results(raw.replace("; h=", "; l=9; h="), zone)).containsExactly(Dkim.Result.FAIL);
  }

  @ParameterizedTest @CsvSource(delimiter = '|', value = {
      // affiché | SPF passe pour | DKIM passe pour | accepté | politique
      "a.fr         | a.fr     |          | true  | REJECT", "a.fr         | mail.a.fr |         | true  | REJECT", "a.fr         | pirate.fr |         | false | REJECT",
      "a.fr         |          | a.fr     | true  | REJECT", "sous.a.fr    |          | a.fr     | true  | QUARANTINE", "sous.a.fr    | pirate.fr | pirate.fr | false | QUARANTINE",
      "exact.fr     | mail.exact.fr |     | false | REJECT", "exact.fr     | exact.fr |          | true  | REJECT", "essai.fr     |          |          | false | QUARANTINE", "client.heberge.fr | autre.heberge.fr | | false | NONE", "client.heberge.fr | client.heberge.fr | | true | NONE"})
  void dmarc(String from, String spf, String dkim, boolean pass, Dmarc.Policy policy) throws Exception {
    var zone = new Zone().add("_dmarc.a.fr", "TXT", "v=DMARC1; p=reject; sp=quarantine").add("_dmarc.exact.fr", "TXT", "v=DMARC1; p=reject; aspf=s").add("_dmarc.essai.fr", "TXT", "v=DMARC1; p=reject; t=y").add("_dmarc.heberge.fr", "TXT", "v=DMARC1; p=none; psd=y").add("_dmarc.fr", "TXT", "bidon");
    var verdict = Dmarc.check(zone, from, spf == null ? Spf.Result.NONE : Spf.Result.PASS, spf == null ? "" : spf, dkim == null ? List.of() : List.of(new Dkim.Check(Dkim.Result.PASS, dkim, "s", null)));
    assertThat(verdict).isEqualTo(new Dmarc.Verdict(true, pass, policy));
  }
}
