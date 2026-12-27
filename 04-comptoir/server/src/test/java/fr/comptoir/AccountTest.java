package fr.comptoir;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

class AccountTest extends ApiTest {

  @Test
  void inscriptionConnexionEtDeconnexion() {
    var browser = visitor();
    assertThat(browser.get("/api/session").body().toString()).isEqualTo("{\"user\":null}");
    var created = browser.post("/api/accounts", Map.of("email", "Zoe@example.test", "name", " Zoé ", "password", PASSWORD));
    assertThat(created.status()).isEqualTo(201);
    assertThat(created.body().path("user").path("name").asString()).isEqualTo("Zoé");
    assertThat(created.body().toString()).doesNotContain("assword");
    assertThat(browser.get("/api/orders").status()).isEqualTo(200);

    var session = browser.cookie("comptoir_session").orElseThrow();
    assertThat(browser.send("DELETE", "/api/session", null, Map.of()).status()).isEqualTo(204);
    // Rejouer l'ancien cookie ne redonne pas accès : la session est détruite côté serveur.
    var thief = visitor();
    thief.sendCsrf = false;
    assertThat(thief.send("GET", "/api/orders", null, Map.of("Cookie", "comptoir_session=" + session)).status()).isEqualTo(401);

    assertThat(browser.post("/api/session", Map.of("email", "zoe@EXAMPLE.test", "password", PASSWORD)).status()).isEqualTo(200);
    assertThat(browser.get("/api/orders").status()).isEqualTo(200);
  }

  @Test
  void laSessionChangeALaConnexion() {
    var browser = customer();
    var email = browser.get("/api/session").body().path("user").path("email").asString();
    var before = browser.cookie("comptoir_session").orElseThrow();
    browser.post("/api/session", Map.of("email", email, "password", PASSWORD));
    assertThat(browser.cookie("comptoir_session").orElseThrow()).isNotEqualTo(before);
  }

  @Test
  void refuseIdentifiantsInvalidesSansRevelerLeCompte() {
    var email = customer().get("/api/session").body().path("user").path("email").asString();
    var wrong = visitor().post("/api/session", Map.of("email", email, "password", "autre-mot-de-passe"));
    var unknown = visitor().post("/api/session", Map.of("email", "personne@example.test", "password", "autre-mot-de-passe"));
    assertThat(wrong.status()).isEqualTo(401);
    assertThat(unknown).isEqualTo(wrong);
  }

  @Test
  void refuseInscriptionInvalideOuEnDouble() {
    var browser = visitor();
    var valid = Map.of("email", "a@example.test", "name", "A", "password", PASSWORD);
    assertThat(browser.post("/api/accounts", Map.of("email", "pas-un-email", "name", "A", "password", PASSWORD)).body().path("details").asString()).isEqualTo("email");
    assertThat(browser.post("/api/accounts", Map.of("email", "a@example.test", "name", "A", "password", "court")).status()).isEqualTo(400);
    assertThat(browser.post("/api/accounts", Map.of("email", "a@example.test", "name", "A", "password", "é".repeat(40))).status()).isEqualTo(400);
    // Un champ inconnu est refusé : impossible de s'attribuer un rôle.
    assertThat(browser.post("/api/accounts", Map.of("email", "a@example.test", "name", "A", "password", PASSWORD, "admin", true)).status()).isEqualTo(400);
    assertThat(browser.post("/api/accounts", valid).status()).isEqualTo(201);
    assertThat(visitor().post("/api/accounts", Map.of("email", "A@Example.test", "name", "B", "password", PASSWORD)).code()).isEqualTo("EMAIL_TAKEN");
  }

  @Test
  void exigeLeJetonCsrf() {
    var browser = customer();
    var product = product("Carnet", 500, 5);
    browser.sendCsrf = false;
    assertThat(browser.order(java.util.UUID.randomUUID(), 500, product, 1).status()).isEqualTo(403);
    assertThat(browser.send("DELETE", "/api/session", null, Map.of()).status()).isEqualTo(403);
    assertThat(stock(product)).isEqualTo(5);
  }

  @Test
  void reserveLaGestionAuxAdministrateurs() {
    assertThat(visitor().get("/api/admin/products").status()).isEqualTo(401);
    assertThat(customer().get("/api/admin/products").status()).isEqualTo(403);
    assertThat(customer().post("/api/admin/orders/1/ship", null).status()).isEqualTo(403);
    assertThat(admin().get("/api/admin/products").status()).isEqualTo(200);
  }

  @Test
  void sertLInterfaceEtNExposeQueLaSante() {
    var browser = visitor();
    assertThat(browser.get("/commandes/12").status()).isEqualTo(200);
    assertThat(browser.get("/actuator/health").body().path("status").asString()).isEqualTo("UP");
    assertThat(browser.get("/actuator/env").status()).isEqualTo(404);
    assertThat(browser.get("/api/inconnu").code()).isEqualTo("NOT_FOUND");
  }
}
