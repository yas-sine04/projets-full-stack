package fr.sesame;

import static org.assertj.core.api.Assertions.assertThat;

import fr.sesame.crypto.Crypto;
import fr.sesame.crypto.Totp;
import fr.sesame.TestServer.Answer;
import fr.sesame.TestServer.Browser;
import fr.sesame.webauthn.Device;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

@ExtendWith(TestServer.Shared.class)
class AccountTest {
  private final TestServer server = TestServer.get();

  private static byte[] unbase32(String s) {
    var out = new java.io.ByteArrayOutputStream();
    int buffer = 0, bits = 0;
    for (char c : s.toCharArray()) { buffer = buffer << 5 | "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".indexOf(c); bits += 5; if (bits >= 8) { bits -= 8; out.write(buffer >> bits); buffer &= (1 << bits) - 1; } }
    return out.toByteArray();
  }

  private String code(byte[] secret, int shift) { return Totp.code(secret, server.core().now().getEpochSecond() / 30 + shift); }

  private Answer password(Browser b, String email, String password) { return b.api("POST", "/login", Map.of("email", email, "password", password)); }

  private void addPasskey(Browser b, Device d) {
    String challenge = b.api("POST", "/account/passkeys/options", null).expect(200).json().path("challenge").asText();
    var r = d.create(challenge);
    b.api("POST", "/account/passkeys", Map.of("challenge", challenge, "clientData", Crypto.base64(r.clientData()), "attestation", Crypto.base64(r.data()), "name", "Téléphone")).expect(204);
  }

  private Answer passkey(Browser b, Device d) {
    String challenge = b.api("POST", "/passkey/options", null).expect(200).json().path("challenge").asText();
    return assertion(b, d, challenge, d.get(challenge));
  }

  private static Answer assertion(Browser b, Device d, String challenge, Device.Response r) {
    return b.api("POST", "/passkey/login", Map.of("challenge", challenge, "id", Crypto.base64(d.id), "clientData", Crypto.base64(r.clientData()), "authenticatorData", Crypto.base64(r.data()), "signature", Crypto.base64(r.signature())));
  }

  @Test
  void asksForTheSecondFactorAndNeverTwiceWithTheSameCode() {
    String email = server.person("Ana");
    Browser b = server.browser().signIn(email);
    byte[] secret = unbase32(b.api("POST", "/account/totp", null).expect(200).json().path("secret").asText());
    b.api("POST", "/account/totp/confirm", Map.of("code", "000000")).expect(422);
    var recovery = b.api("POST", "/account/totp/confirm", Map.of("code", code(secret, 0))).expect(200).json().path("codes");
    assertThat(recovery).hasSize(10);
    b.api("POST", "/account/totp", null).expect(409);

    Browser other = server.browser();
    String ticket = password(other, email, TestServer.PASSWORD).expect(200).json().path("ticket").asText();
    assertThat(other.signedIn()).isFalse();
    other.api("POST", "/login/second", Map.of("ticket", ticket, "code", code(secret, 0))).expect(401); // déjà servi à l'activation
    other.api("POST", "/login/second", Map.of("ticket", ticket, "code", code(secret, 1))).expect(200);
    assertThat(other.signedIn()).isTrue();
    other.api("POST", "/login/second", Map.of("ticket", ticket, "code", code(secret, 1))).expect(410);

    Browser lost = server.browser();
    String again = password(lost, email, TestServer.PASSWORD).json().path("ticket").asText();
    lost.api("POST", "/login/second", Map.of("ticket", again, "code", recovery.get(3).asText().toUpperCase().replace("-", " "))).expect(200);
    String third = password(lost, email, TestServer.PASSWORD).json().path("ticket").asText();
    server.browser().api("POST", "/login/second", Map.of("ticket", third, "code", recovery.get(3).asText())).expect(401);
  }

  @Test
  void signsInWithAPasskeyAlone() {
    String email = server.person("Bo");
    Browser b = server.browser().signIn(email);
    Device d = new Device(-7, server.address());
    addPasskey(b, d);
    Browser other = server.browser();
    passkey(other, d).expect(200);
    var me = other.get("/api/session").json().path("me");
    assertThat(me.path("email").asText()).isEqualTo(email);
    assertThat(me.path("strong").asBoolean()).isTrue();

    String challenge = other.api("POST", "/passkey/options", null).json().path("challenge").asText();
    var r = d.get(challenge);
    assertion(server.browser(), d, challenge, r).expect(200);
    d.count += 5;
    assertion(server.browser(), d, challenge, r).expect(401); // défi déjà consommé
    passkey(server.browser(), new Device(-7, server.address())).expect(401);
    Device elsewhere = new Device(-7, "https://pirate.fr");
    assertThat(passkey(server.browser(), elsewhere).status()).isEqualTo(401);
  }

  @Test
  void aStolenPasswordCannotTouchTheOtherFactors() {
    String email = server.person("Chloé");
    addPasskey(server.browser().signIn(email), new Device(-8, server.address()));
    Browser thief = server.browser().signIn(email);
    assertThat(thief.api("POST", "/account/passkeys/options", null).expect(403).json().path("code").asText()).isEqualTo("CONFIRM");
    thief.api("PUT", "/account/password", Map.of("password", "un autre mot de passe")).expect(403);
    thief.api("POST", "/account/totp", null).expect(403);
  }

  @Test
  void asksAgainAfterAWhile() {
    Browser b = server.browser().signIn(server.person("Dan"));
    server.advance(Duration.ofMinutes(16));
    assertThat(b.signedIn()).isTrue();
    b.api("PUT", "/account/password", Map.of("password", "un autre mot de passe")).expect(403);
    server.advance(Duration.ofDays(8));
    assertThat(b.signedIn()).isFalse();
  }

  @Test
  void slowsGuessingDownEvenInParallel() throws Exception {
    String email = server.person("Eve");
    try (var pool = Executors.newFixedThreadPool(12)) {
      var tries = IntStream.range(0, 40).mapToObj(i -> pool.submit(() -> password(server.browser(), email, "mauvais mot " + i).status())).toList();
      int judged = 0;
      for (var t : tries) if (t.get() == 401) judged++;
      assertThat(judged).isEqualTo(10);
    }
    password(server.browser(), email, TestServer.PASSWORD).expect(429);
    server.advance(Duration.ofMinutes(16));
    password(server.browser(), email, TestServer.PASSWORD).expect(200);
    // Un compte inconnu reçoit exactement la même réponse.
    assertThat(password(server.browser(), "personne@test.fr", "x").text()).isEqualTo(password(server.browser(), email, "x").text());
  }

  @Test
  void aNewPasswordClosesTheOtherSessions() {
    String email = server.person("Fay");
    Browser here = server.browser().signIn(email), there = server.browser().signIn(email);
    here.api("PUT", "/account/password", Map.of("password", "court")).expect(422);
    here.api("PUT", "/account/password", Map.of("password", "un autre mot de passe")).expect(204);
    assertThat(here.signedIn()).isTrue();
    assertThat(there.signedIn()).isFalse();
    password(server.browser(), email, TestServer.PASSWORD).expect(401);
  }

  @Test
  void aLinkWorksOnceAndKeepsTheSecondFactor() {
    String email = server.person("Gus");
    Browser b = server.browser().signIn(email), admin = server.admin();
    byte[] secret = unbase32(b.api("POST", "/account/totp", null).json().path("secret").asText());
    b.api("POST", "/account/totp/confirm", Map.of("code", code(secret, -1))).expect(200);
    String id = b.get("/api/session").json().path("me").path("id").asText();
    String old = admin.api("POST", "/admin/users/" + id + "/link", null).expect(200).json().path("link").asText(), link = admin.api("POST", "/admin/users/" + id + "/link", null).expect(200).json().path("link").asText();
    server.browser().get("/api/links/" + old.split("#")[1]).expect(410);
    Browser fresh = server.browser();
    assertThat(fresh.get("/api/links/" + link.split("#")[1]).expect(200).json().path("email").asText()).isEqualTo(email);
    assertThat(fresh.api("POST", "/links/" + link.split("#")[1], Map.of("password", "nouveau mot de passe")).expect(200).json().has("ticket")).isTrue();
    assertThat(fresh.signedIn()).isFalse();
    assertThat(b.signedIn()).isFalse();
    fresh.api("POST", "/links/" + link.split("#")[1], Map.of("password", "encore un nouveau")).expect(410);
  }

  @Test
  void keepsAdministrationToAdministrators() {
    String email = server.person("Hal");
    Browser b = server.browser().signIn(email), admin = server.admin();
    for (String path : List.of("users", "groups", "clients", "events")) { b.get("/api/admin/" + path).expect(403); server.browser().get("/api/admin/" + path).expect(401); admin.get("/api/admin/" + path).expect(200); }
    b.api("POST", "/admin/keys", null).expect(403);
    String self = admin.get("/api/session").json().path("me").path("id").asText(), hal = b.get("/api/session").json().path("me").path("id").asText();
    admin.api("PUT", "/admin/users/" + self, Map.of("name", "Chef", "email", "chef@test.fr", "admin", false, "disabled", false)).expect(422);
    admin.api("DELETE", "/admin/users/" + self, null).expect(422);
    admin.api("PUT", "/admin/users/" + hal, Map.of("name", "Hal", "email", email, "admin", false, "disabled", true)).expect(204);
    assertThat(b.signedIn()).isFalse();
    password(server.browser(), email, TestServer.PASSWORD).expect(401);
  }

  @Test
  void refusesOtherSites() {
    Browser b = server.browser().signIn(server.person("Ida"));
    b.send("DELETE", "/api/session", "application/json", "{}", "Origin", "https://pirate.fr").expect(403);
    b.send("DELETE", "/api/session", "application/json", "{}", "Sec-Fetch-Site", "same-site").expect(403);
    b.send("POST", "/api/login", "text/plain", "{}").expect(415);
    assertThat(b.signedIn()).isTrue();
    var headers = b.get("/connexion").raw().headers();
    assertThat(headers.firstValue("Content-Security-Policy").orElse("")).contains("frame-ancestors 'none'", "script-src 'self'");
    assertThat(headers.firstValue("Referrer-Policy")).contains("no-referrer");
  }
}
