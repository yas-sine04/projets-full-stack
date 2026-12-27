package fr.guichet;

import static org.assertj.core.api.Assertions.assertThat;

import fr.guichet.org.Agent;
import fr.guichet.ticket.Priority;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** Les pages telles qu'un navigateur sans JavaScript les utilise : formulaires, redirections et cookies. */
class WebTest extends IntegrationTest {
  @Test
  void toutLeParcoursSansJavaScript() {
    var owner = new Browser();
    owner.get("/inscription");
    var home = owner.post("/inscription", Map.of("organisation", "Café & Cie", "name", "Zoé", "email", email(), "password", PASSWORD));
    assertThat(home.uri().getPath()).isEqualTo("/demandes");
    var form = Pattern.compile("/o/cafe-cie-\\d+").matcher(home.body());
    assertThat(form.find()).isTrue();

    var client = new Browser();
    assertThat(client.get(form.group()).body()).contains("Café &amp; Cie");
    var hostile = "<script>alert(1)</script>";
    var tracking = client.post(form.group(), Map.of("name", "Nadia", "email", "nadia@example.test", "subject", hostile, "body", "Ligne 1\nLigne 2"));
    assertThat(tracking.uri().getPath()).startsWith("/suivi/");
    assertThat(tracking.body()).contains("Votre demande est enregistrée").contains("&lt;script&gt;").doesNotContain(hostile);

    assertThat(owner.get("/demandes/1").body()).contains("Première réponse avant").doesNotContain(hostile);
    var seen = Pattern.compile("name=\"lastSeen\" form=\"reply\" value=\"(\\d+)\"").matcher(owner.get("/demandes/1").body());
    assertThat(seen.find()).isTrue();
    owner.post("/demandes/1/note", Map.of("body", "note-secrete"));
    var sent = owner.post("/demandes/1/reponse", Map.of("body", "Bonjour Nadia", "next", "WAITING", "lastSeen", seen.group(1)));
    assertThat(sent.body()).contains("Bonjour Nadia", "note-secrete", "Délai suspendu");
    var page = client.get(tracking.uri().toString()).body();
    assertThat(page).contains("Bonjour Nadia", "nous attendons votre réponse").doesNotContain("note-secrete").doesNotContain("a changé");
    client.post(tracking.uri().getPath(), Map.of("body", "Merci"));

    // L'agent répond sans avoir rechargé : rien ne part et son texte est rendu.
    var crossed = owner.post("/demandes/1/reponse", Map.of("body", "mon brouillon", "next", "SOLVED", "lastSeen", seen.group(1)));
    assertThat(crossed.statusCode()).isEqualTo(422);
    assertThat(crossed.body()).contains("mon brouillon</textarea>", "Un autre message est arrivé");
    assertThat(client.get(tracking.uri().toString()).body()).doesNotContain("mon brouillon");
  }

  @Test
  void protegeLesPages() {
    var admin = organisation("Alpha");
    var alex = colleague(admin, "Alex");
    var visitor = new Browser();
    assertThat(visitor.get("/").body()).contains("Ouvrir un guichet");
    assertThat(visitor.get("/demandes").uri().getPath()).isEqualTo("/connexion");
    var refresh = visitor.get("/demandes", "HX-Request", "true");
    assertThat(refresh.statusCode()).isEqualTo(401);
    assertThat(refresh.headers().firstValue("HX-Refresh")).contains("true");
    assertThat(visitor.get("/suivi/faux").statusCode()).isEqualTo(404);
    assertThat(visitor.get("/suivi/faux").body()).contains("Page introuvable");
    assertThat(visitor.get("/o/inconnue").statusCode()).isEqualTo(404);
    assertThat(visitor.get("/invitation/faux").statusCode()).isEqualTo(404);
    assertThat(visitor.get("/actuator/health").statusCode()).isEqualTo(200);

    var agent = new Browser().signIn(alex);
    assertThat(agent.get("/reglages").statusCode()).isEqualTo(403);
    assertThat(agent.post("/equipe/" + admin.id(), Map.of("active", "false")).statusCode()).isEqualTo(403);
    assertThat(agent.get("/demandes/99").statusCode()).isEqualTo(404);
    assertThat(agent.get("/demandes/abc").statusCode()).isEqualTo(404);
    agent.csrf = "faux";
    ticket(admin, "Panne");
    var forged = agent.post("/demandes/1/prise", Map.of());
    assertThat(forged.statusCode()).isEqualTo(403);
    assertThat(forged.body()).contains("Action refusée");
    assertThat(tickets.get(admin, 1).assigneeId()).isNull();
  }

  @Test
  void laDemandeDUneAutreOrganisationNExistePas() {
    ticket(organisation("Alpha"), "Secret");
    var stranger = new Browser().signIn(organisation("Beta"));
    assertThat(stranger.get("/demandes/1").statusCode()).isEqualTo(404);
    assertThat(stranger.post("/demandes/1/prise", Map.of()).statusCode()).isEqualTo(404);
    assertThat(stranger.get("/demandes?etat=toutes&q=secret").body()).contains("Aucune demande");
  }

  @Test
  void desactiverDeconnecteAussitot() {
    var admin = organisation("Alpha");
    var alex = colleague(admin, "Alex");
    var browser = new Browser().signIn(alex);
    organisations.setActive(admin, alex.id(), false);
    assertThat(browser.get("/demandes").uri().getPath()).isEqualTo("/connexion");
    assertThat(browser.post("/connexion", Map.of("email", alex.email(), "password", PASSWORD)).body()).contains("incorrect");
  }

  @Test
  void enregistreLesReglagesEtRendLaSaisieFautive() {
    var admin = organisation("Alpha");
    var browser = new Browser().signIn(admin);
    browser.get("/reglages");
    var fields = new HashMap<String, String>();
    fields.put("zone", "America/Montreal");
    fields.put("holidays", "2026-12-25 2026-01-01");
    fields.put("opens-MONDAY", "8:00");
    fields.put("closes-MONDAY", "24:00");
    for (var p : Priority.values()) {
      fields.put("response-" + p, "1,5");
      fields.put("resolution-" + p, "10");
    }
    assertThat(browser.post("/reglages", fields).body()).contains("Réglages enregistrés", "2026-01-01\n2026-12-25", "value=\"24:00\"");
    var saved = organisations.settings(admin.orgId());
    assertThat(saved.week()).hasSize(1);
    assertThat(saved.targets().get(Priority.LOW).responseMinutes()).isEqualTo(90);

    for (var bad : Map.of("holidays", "25/12/2026", "opens-MONDAY", "25:00", "zone", "Mars/Base", "response-LOW", "abc", "resolution-HIGH", "1").entrySet()) {
      var wrong = new HashMap<>(fields);
      wrong.put(bad.getKey(), bad.getValue());
      var reply = browser.post("/reglages", wrong);
      assertThat(reply.statusCode()).as(bad.toString()).isEqualTo(422);
      if (!bad.getKey().equals("zone")) assertThat(reply.body()).contains(bad.getValue());
    }
    assertThat(organisations.settings(admin.orgId())).isEqualTo(saved);
  }

  @Test
  void refuseUnFormulaireInvalideSansPerdreLaSaisie() {
    var browser = new Browser();
    browser.get("/inscription");
    var reply = browser.post("/inscription", Map.of("organisation", "Alpha", "name", "Zoé", "email", "zoe@example.test", "password", "court"));
    assertThat(reply.statusCode()).isEqualTo(422);
    assertThat(reply.body()).contains("au moins 10 caractères", "value=\"zoe@example.test\"").doesNotContain("value=\"court\"");
  }
}
