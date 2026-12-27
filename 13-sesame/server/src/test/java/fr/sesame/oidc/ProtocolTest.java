package fr.sesame.oidc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jwt.JWTParser;
import com.nimbusds.oauth2.sdk.id.ClientID;
import com.nimbusds.oauth2.sdk.id.Issuer;
import com.nimbusds.openid.connect.sdk.Nonce;
import com.nimbusds.openid.connect.sdk.op.OIDCProviderMetadata;
import com.nimbusds.openid.connect.sdk.validators.IDTokenValidator;
import com.nimbusds.openid.connect.sdk.validators.LogoutTokenValidator;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import fr.sesame.Housekeeping;
import fr.sesame.TestServer;
import fr.sesame.TestServer.Answer;
import fr.sesame.TestServer.Browser;
import fr.sesame.TestServer.Registered;
import fr.sesame.crypto.Crypto;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/** Une application face au vrai serveur. Les jetons sont jugés par la bibliothèque de Nimbus, pas par notre propre code. */
@ExtendWith(TestServer.Shared.class)
class ProtocolTest {
  private static final String BACK = "https://app.test/retour", VERIFIER = "un-verificateur-assez-long-pour-la-norme-0123456789", CHALLENGE = Crypto.base64(Crypto.sha256(VERIFIER.getBytes(StandardCharsets.US_ASCII)));
  private final TestServer server = TestServer.get();

  private String authorize(Registered c, String... changes) {
    Map<String, String> q = new HashMap<>(Map.of("client_id", c.id(), "response_type", "code", "redirect_uri", BACK, "scope", "openid profile email", "state", "é t&t", "nonce", "n-1", "code_challenge", CHALLENGE, "code_challenge_method", "S256"));
    for (int i = 0; i < changes.length; i += 2) if (changes[i + 1] == null) q.remove(changes[i]); else q.put(changes[i], changes[i + 1]);
    return "/oauth/authorize?" + TestServer.form(q);
  }

  private static String request(Answer a) {
    a.expect(303);
    assertThat(a.location()).contains("/connexion?demande=");
    return TestServer.query(a.location()).get("demande");
  }

  private JsonNode step(Browser b, String request, Object body) { return b.api("POST", "/requests/" + request, body).expect(200).json(); }

  /** Parcourt la demande jusqu'au bout, en donnant son accord s'il est demandé, et rend le code. */
  private String code(Browser b, String address) {
    String to = b.get(address).expect(303).location();
    if (to.contains("/connexion?demande=")) {
      String request = TestServer.query(to).get("demande");
      JsonNode s = step(b, request, null);
      if (s.path("step").asText().equals("CONSENT")) s = step(b, request, Map.of("allow", true, "user", s.path("user").path("id").asText()));
      to = s.path("redirect").asText();
    }
    assertThat(to).startsWith(BACK + "?");
    var q = TestServer.query(to);
    assertThat(q).containsEntry("state", "é t&t").containsEntry("iss", server.address());
    return q.get("code");
  }

  private Answer token(Registered c, Map<String, String> values, String... changes) {
    Map<String, String> f = new HashMap<>(values);
    for (int i = 0; i < changes.length; i += 2) if (changes[i + 1] == null) f.remove(changes[i]); else f.put(changes[i], changes[i + 1]);
    if (c.secret() == null) f.putIfAbsent("client_id", c.id());
    return post(c, "/oauth/token", f);
  }

  private Answer post(Registered c, String path, Map<String, String> f) {
    String basic = "Basic " + Base64.getEncoder().encodeToString((c.id() + ":" + c.secret()).getBytes(StandardCharsets.UTF_8));
    return c.secret() == null ? server.browser().send("POST", path, "application/x-www-form-urlencoded", TestServer.form(f)) : server.browser().send("POST", path, "application/x-www-form-urlencoded", TestServer.form(f), "Authorization", basic);
  }

  private Answer exchange(Registered c, String code, String... changes) { return token(c, Map.of("grant_type", "authorization_code", "code", code, "redirect_uri", BACK, "code_verifier", VERIFIER), changes); }
  private Answer refresh(Registered c, String token) { return token(c, Map.of("grant_type", "refresh_token", "refresh_token", token)); }
  private int userinfo(String access) { return server.browser().send("GET", "/oauth/userinfo", null, null, "Authorization", "Bearer " + access).status(); }

  private com.nimbusds.jose.jwk.JWKSet keys() throws Exception { return com.nimbusds.jose.jwk.JWKSet.parse(server.browser().get("/oauth/keys").expect(200).text()); }

  @Test
  void satisfiesAnIndependentLibrary() throws Exception {
    var metadata = OIDCProviderMetadata.parse(server.browser().get("/.well-known/openid-configuration").expect(200).text());
    assertThat(metadata.getIssuer()).isEqualTo(new Issuer(server.address()));
    String email = server.person("Jo", "Rédaction");
    Registered c = server.client(Map.of());
    Browser b = server.browser().signIn(email);
    JsonNode t = exchange(c, code(b, authorize(c, "scope", "openid profile email groups inconnu"))).expect(200).json();
    assertThat(t.path("scope").asText()).isEqualTo("openid profile email groups");
    assertThat(t.has("refresh_token")).isFalse();
    var judge = new IDTokenValidator(new Issuer(server.address()), new ClientID(c.id()), JWSAlgorithm.RS256, keys());
    judge.setMaxClockSkew(60 + (int) server.ahead().toSeconds()); // elle lit la vraie heure, pas la nôtre
    var claims = judge.validate(JWTParser.parse(t.path("id_token").asText()), new Nonce("n-1"));
    assertThat(claims.getStringClaim("email")).isEqualTo(email);
    assertThat(claims.getStringListClaim("groups")).containsExactly("Rédaction");
    assertThat(claims.getStringListClaim("amr")).containsExactly("pwd");
    assertThat(claims.getStringClaim("at_hash")).isEqualTo(Crypto.base64(Arrays.copyOf(Crypto.hash(t.path("access_token").asText()), 16)));
    var info = server.browser().send("GET", "/oauth/userinfo", null, null, "Authorization", "Bearer " + t.path("access_token").asText()).expect(200).json();
    assertThat(info.path("sub").asText()).isEqualTo(claims.getSubject().getValue());
    assertThat(info.path("name").asText()).isEqualTo("Jo");
    // Un jeton d'identité n'ouvre rien.
    assertThat(userinfo(t.path("id_token").asText())).isEqualTo(401);
    server.advance(Duration.ofMinutes(11));
    assertThat(userinfo(t.path("access_token").asText())).isEqualTo(401);
  }

  @Test
  void sendsNobodyToAnUnknownAddress() {
    Registered c = server.client(Map.of("redirectUris", List.of(BACK, "http://127.0.0.1/retour?a=1")));
    for (String bad : new String[] {BACK + "/", BACK + "?x=1", "https://app.test/retour/../autre", "http://app.test/retour", "https://pirate.fr/retour", "https://app.test@pirate.fr/retour", "javascript:alert(1)", "http://127.0.0.1:99/autre?a=1", "http://127.0.0.1.pirate.fr/retour?a=1", "http://localhost:99/retour?a=1", null})
      assertThat(server.browser().get(authorize(c, "redirect_uri", bad)).expect(303).location()).as(bad).startsWith(server.address() + "/erreur?");
    assertThat(server.browser().get(authorize(new Registered("inconnue", null))).location()).contains("/erreur?");
    request(server.browser().get(authorize(c, "redirect_uri", "http://127.0.0.1:51234/retour?a=1")));
    assertThat(server.browser().get(authorize(c) + "&state=2").location()).contains("/erreur?");
    for (String bad : List.of("http://exemple.fr/", "javascript:alert(1)", "https://a.fr/#x", "monapp:/retour", "https://moi@a.fr/", "/retour")) server.admin().api("POST", "/admin/clients", Map.of("name", "x", "secret", true, "redirectUris", List.of(bad))).expect(422);
  }

  @Test
  void reportsMistakesToTheApplication() {
    Registered open = server.client(Map.of("secret", false));
    Map<String[], String> cases = new HashMap<>();
    cases.put(new String[] {"response_type", "token"}, "unsupported_response_type");
    cases.put(new String[] {"code_challenge", null, "code_challenge_method", null}, "invalid_request");
    cases.put(new String[] {"code_challenge_method", "plain"}, "invalid_request");
    cases.put(new String[] {"scope", "inconnu"}, "invalid_scope");
    cases.put(new String[] {"prompt", "none login"}, "invalid_request");
    cases.put(new String[] {"request", "x"}, "request_not_supported");
    cases.put(new String[] {"prompt", "none"}, "login_required");
    cases.forEach((changes, error) -> assertThat(TestServer.query(server.browser().get(authorize(open, changes)).location())).as(error).containsEntry("error", error).containsEntry("state", "é t&t").doesNotContainKey("code"));
  }

  @Test
  void checksEverythingBeforeGivingTokens() {
    Browser b = server.browser().signIn(server.person("Kim"));
    Registered c = server.client(Map.of()), other = server.client(Map.of());
    code(b, authorize(c));
    exchange(c, code(b, authorize(c)), "code_verifier", VERIFIER + "x").expect(400);
    exchange(c, code(b, authorize(c)), "code_verifier", null).expect(400);
    exchange(c, code(b, authorize(c, "code_challenge", null, "code_challenge_method", null))).expect(400); // vérificateur sans défi
    exchange(c, code(b, authorize(c)), "redirect_uri", "https://app.test/autre").expect(400);
    exchange(other, code(b, authorize(c))).expect(400);
    exchange(new Registered(c.id(), "faux"), code(b, authorize(c))).expect(401);
    exchange(new Registered(c.id(), null), code(b, authorize(c))).expect(401);
    String late = code(b, authorize(c));
    server.advance(Duration.ofSeconds(61));
    assertThat(exchange(c, late).expect(400).json().path("error").asText()).isEqualTo("invalid_grant");
  }

  @Test
  void aReplayedCodeCutsTheAccess() throws Exception {
    Browser b = server.browser().signIn(server.person("Léo"));
    Registered c = server.client(Map.of());
    String code = code(b, authorize(c));
    String access = exchange(c, code).expect(200).json().path("access_token").asText();
    assertThat(userinfo(access)).isEqualTo(200);
    exchange(c, code).expect(400);
    assertThat(userinfo(access)).isEqualTo(401);
    // Vingt échanges simultanés du même code : un seul peut réussir.
    String raced = code(b, authorize(c));
    try (var pool = Executors.newFixedThreadPool(20)) {
      var all = IntStream.range(0, 20).mapToObj(i -> pool.submit(() -> exchange(c, raced).status())).toList();
      int won = 0;
      for (var f : all) if (f.get() == 200) won++;
      assertThat(won).isEqualTo(1);
    }
  }

  @Test
  void rotatesRefreshTokensAndSpotsTheft() {
    String email = server.person("Mia");
    Browser b = server.browser().signIn(email);
    Registered c = server.client(Map.of());
    var first = exchange(c, code(b, authorize(c, "scope", "openid offline_access"))).expect(200).json();
    String one = first.path("refresh_token").asText();
    var second = refresh(c, one).expect(200).json();
    refresh(c, one).expect(200); // réponse perdue, redemandée aussitôt
    b.api("DELETE", "/session", null).expect(204);
    var third = refresh(c, second.path("refresh_token").asText()).expect(200).json(); // l'accès hors connexion survit
    assertThat(userinfo(third.path("access_token").asText())).isEqualTo(200);
    refresh(server.client(Map.of()), third.path("refresh_token").asText()).expect(400);
    server.advance(Duration.ofSeconds(11));
    refresh(c, one).expect(400); // un voleur, ou la victime après lui
    refresh(c, third.path("refresh_token").asText()).expect(400);
    assertThat(userinfo(third.path("access_token").asText())).isEqualTo(401);
    assertThat(server.browser().signIn(email).get("/api/account/events").text()).contains("TOKEN_REPLAYED");
  }

  @Test
  void consentIsAskedOnceForWhatItCovers() {
    String email = server.person("Noé");
    Browser b = server.browser().signIn(email);
    Registered c = server.client(Map.of());
    String request = request(b.get(authorize(c)));
    var s = step(b, request, null);
    assertThat(s.path("step").asText()).isEqualTo("CONSENT");
    assertThat(s.path("site").asText()).isEqualTo("app.test");
    // Un accord donné pour un autre compte affiché ne compte pas.
    assertThat(step(b, request, Map.of("allow", true, "user", "00000000-0000-0000-0000-000000000000")).path("step").asText()).isEqualTo("CONSENT");
    assertThat(TestServer.query(b.get(authorize(c, "prompt", "none")).location())).containsEntry("error", "consent_required");
    step(b, request, Map.of("allow", true, "user", s.path("user").path("id").asText()));
    b.api("POST", "/requests/" + request, null).expect(410);
    assertThat(b.get(authorize(c, "prompt", "none")).location()).startsWith(BACK + "?code=");
    assertThat(step(b, request(b.get(authorize(c, "scope", "openid groups"))), null).path("step").asText()).isEqualTo("CONSENT");
    assertThat(step(b, request(b.get(authorize(c, "prompt", "consent"))), null).path("step").asText()).isEqualTo("CONSENT");
    assertThat(TestServer.query(step(b, request(b.get(authorize(c, "prompt", "consent"))), Map.of("allow", false)).path("redirect").asText())).containsEntry("error", "access_denied");
    b.api("DELETE", "/account/applications/" + c.id(), null).expect(204);
    request(b.get(authorize(c)));
  }

  @Test
  void obeysPromptAndMaxAge() {
    String email = server.person("Oli");
    Browser b = server.browser().signIn(email);
    Registered c = server.client(Map.of("trusted", true));
    assertThat(b.get(authorize(c)).location()).startsWith(BACK);
    String request = request(b.get(authorize(c, "prompt", "login")));
    assertThat(step(b, request, null).path("step").asText()).isEqualTo("LOGIN");
    b.signIn(email);
    assertThat(step(b, request, null).has("redirect")).isTrue();
    server.advance(Duration.ofMinutes(5));
    assertThat(b.get(authorize(c, "max_age", "600")).location()).startsWith(BACK);
    assertThat(TestServer.query(b.get(authorize(c, "max_age", "60", "prompt", "none")).location())).containsEntry("error", "login_required");
  }

  @Test
  void keepsAReservedApplicationClosed() {
    Registered c = server.client(Map.of("everyone", false, "trusted", true));
    var admin = server.admin();
    admin.api("POST", "/admin/groups", Map.of("name", "Paie"));
    admin.api("PUT", "/admin/clients/" + c.id(), Map.of("name", "Paie", "secret", true, "redirectUris", List.of(BACK), "trusted", true, "everyone", false, "groups", List.of("Paie"))).expect(204);
    Browser out = server.browser().signIn(server.person("Pia"));
    assertThat(step(out, request(out.get(authorize(c))), null).path("step").asText()).isEqualTo("FORBIDDEN");
    String email = server.person("Quy", "Paie");
    Browser in = server.browser().signIn(email);
    var t = exchange(c, code(in, authorize(c, "scope", "openid offline_access"))).expect(200).json();
    String id = in.get("/api/session").json().path("me").path("id").asText();
    admin.api("PUT", "/admin/users/" + id, Map.of("name", "Quy", "email", email, "admin", false, "disabled", false, "groups", List.of())).expect(204);
    refresh(c, t.path("refresh_token").asText()).expect(400);
  }

  @Test
  void demandsAStrongerLogin() {
    Registered c = server.client(Map.of("strong", true, "trusted", true));
    Browser b = server.browser().signIn(server.person("Rio"));
    String request = request(b.get(authorize(c)));
    assertThat(step(b, request, null).path("step").asText()).isEqualTo("ENROLL");
    var device = new fr.sesame.webauthn.Device(-7, server.address());
    String challenge = b.api("POST", "/account/passkeys/options", null).json().path("challenge").asText();
    var r = device.create(challenge);
    b.api("POST", "/account/passkeys", Map.of("challenge", challenge, "clientData", Crypto.base64(r.clientData()), "attestation", Crypto.base64(r.data()), "name", "Clé")).expect(204);
    assertThat(step(b, request, null).has("redirect")).isTrue();
  }

  @Test
  void connectsADeviceWithoutBrowser() {
    Registered c = server.client(Map.of("secret", false, "device", true, "redirectUris", List.of()));
    var d = post(c, "/oauth/device", Map.of("client_id", c.id(), "scope", "openid offline_access")).expect(200).json();
    Map<String, String> poll = Map.of("grant_type", "urn:ietf:params:oauth:grant-type:device_code", "device_code", d.path("device_code").asText());
    assertThat(token(c, poll).expect(400).json().path("error").asText()).isEqualTo("authorization_pending");
    assertThat(token(c, poll).expect(400).json().path("error").asText()).isEqualTo("slow_down");
    Browser b = server.browser().signIn(server.person("Sam"));
    String code = d.path("user_code").asText();
    b.api("POST", "/devices/BCDF-GHJK", null).expect(404);
    assertThat(b.api("POST", "/devices/" + code.toLowerCase().replace("-", ""), null).expect(200).json().path("application").asText()).isEqualTo("Essai");
    b.api("POST", "/devices/" + code, Map.of("allow", true)).expect(200);
    b.api("POST", "/devices/" + code, Map.of("allow", true)).expect(404);
    var t = token(c, poll).expect(200).json();
    assertThat(userinfo(t.path("access_token").asText())).isEqualTo(200);
    token(c, poll).expect(400);
    post(server.client(Map.of()), "/oauth/device", Map.of("scope", "openid")).expect(400);
  }

  @Test
  void letsAServiceActForItself() throws Exception {
    Registered c = server.client(Map.of("service", true, "redirectUris", List.of(), "audience", "https://api.test"));
    var t = token(c, Map.of("grant_type", "client_credentials")).expect(200).json();
    var jwt = SignedJWT.parse(t.path("access_token").asText());
    assertThat(jwt.getHeader().getType().getType()).isEqualTo("at+jwt");
    assertThat(jwt.getJWTClaimsSet().getAudience()).containsExactly("https://api.test");
    assertThat(jwt.verify(new com.nimbusds.jose.crypto.RSASSAVerifier(keys().getKeyByKeyId(jwt.getHeader().getKeyID()).toRSAKey()))).isTrue();
    assertThat(userinfo(t.path("access_token").asText())).isEqualTo(401);
    assertThat(post(c, "/oauth/introspect", Map.of("token", t.path("access_token").asText())).json().path("active").asBoolean()).isTrue();
    token(server.client(Map.of()), Map.of("grant_type", "client_credentials")).expect(400);
  }

  @Test
  void revokesAndInspects() {
    Browser b = server.browser().signIn(server.person("Tia"));
    Registered c = server.client(Map.of()), other = server.client(Map.of());
    var t = exchange(c, code(b, authorize(c, "scope", "openid offline_access"))).expect(200).json();
    String refresh = t.path("refresh_token").asText(), access = t.path("access_token").asText();
    assertThat(post(c, "/oauth/introspect", Map.of("token", refresh)).json().path("active").asBoolean()).isTrue();
    assertThat(post(other, "/oauth/introspect", Map.of("token", refresh)).json().path("active").asBoolean()).isFalse();
    post(other, "/oauth/revoke", Map.of("token", refresh)).expect(200);
    assertThat(userinfo(access)).isEqualTo(200);
    post(c, "/oauth/revoke", Map.of("token", refresh)).expect(200);
    assertThat(userinfo(access)).isEqualTo(401);
    assertThat(post(c, "/oauth/introspect", Map.of("token", access)).json().toString()).isEqualTo("{\"active\":false}");
    refresh(c, refresh).expect(400);
    post(c, "/oauth/revoke", Map.of("token", "n'importe quoi")).expect(200);
  }

  @Test
  void signsOutEverywhere() throws Exception {
    var received = new CopyOnWriteArrayList<String>();
    HttpServer app = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    app.createContext("/", x -> {
      received.add(new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
      x.sendResponseHeaders(received.size() == 1 ? 503 : 200, -1); // la première annonce échoue
      x.close();
    });
    app.start();
    try {
      Registered c = server.client(Map.of("noticeUri", "http://localhost:" + app.getAddress().getPort() + "/fin"));
      Browser b = server.browser().signIn(server.person("Uma"));
      var t = exchange(c, code(b, authorize(c))).expect(200).json();
      String hint = t.path("id_token").asText();
      // Sans preuve, on demande confirmation : un site quelconque ne peut pas déconnecter les gens.
      String ask = b.get("/oauth/logout?post_logout_redirect_uri=https://pirate.fr/").expect(303).location();
      assertThat(ask).contains("/deconnexion?demande=");
      assertThat(b.signedIn()).isTrue();
      server.advance(Duration.ofMinutes(20)); // un jeton expiré reste une preuve
      var done = b.get("/oauth/logout?" + TestServer.form(Map.of("id_token_hint", hint, "post_logout_redirect_uri", "https://app.test/", "state", "s"))).expect(303);
      assertThat(done.location()).isEqualTo("https://app.test/?state=s");
      assertThat(b.signedIn()).isFalse();
      assertThat(userinfo(t.path("access_token").asText())).isEqualTo(401);
      wait(received, 1);
      server.advance(Duration.ofSeconds(31));
      wait(received, 2);
      String token = TestServer.query("?" + received.get(1)).get("logout_token");
      var claims = new LogoutTokenValidator(new Issuer(server.address()), new ClientID(c.id()), JWSAlgorithm.RS256, keys()).validate(JWTParser.parse(token));
      assertThat(claims.getSessionID().getValue()).isEqualTo(JWTParser.parse(hint).getJWTClaimsSet().getStringClaim("sid"));
      Thread.sleep(1500);
      assertThat(received).hasSize(2);
    } finally {
      app.stop(0);
    }
  }

  private static void wait(List<?> list, int size) throws InterruptedException {
    for (int i = 0; list.size() < size; i++) { if (i > 100) throw new AssertionError("Annonce jamais reçue"); Thread.sleep(100); }
  }

  @Test
  void leavesNoSecretInTheDatabase() {
    String email = server.person("Val");
    Browser b = server.browser().signIn(email);
    Registered c = server.client(Map.of());
    String code = code(b, authorize(c, "scope", "openid offline_access")), pending = request(b.get(authorize(c, "prompt", "login")));
    var t = exchange(c, code).expect(200).json();
    String totp = b.api("POST", "/account/totp", null).expect(200).json().path("secret").asText();
    String dump = server.core().db().withHandle(h -> { var all = new StringBuilder(); for (String table : server.tables()) all.append(h.createQuery("SELECT coalesce(string_agg(t::text, E'\\n'), '') FROM " + table + " t").mapTo(String.class).one()); return all.toString(); });
    assertThat(dump).contains(email);
    for (String secret : List.of(code, pending, t.path("refresh_token").asText(), t.path("access_token").asText(), c.secret(), TestServer.PASSWORD, totp)) {
      assertThat(dump).doesNotContain(secret);
      assertThat(dump).doesNotContain(java.util.HexFormat.of().formatHex(secret.getBytes(StandardCharsets.UTF_8)));
    }
  }

  @Test
  void renewsItsKeysWithoutSurprisingAnyone() throws Exception {
    Registered c = server.client(Map.of("service", true, "redirectUris", List.of()));
    var work = new Housekeeping(server.core());
    var published = new java.util.HashSet<String>();
    var used = new java.util.LinkedHashSet<String>();
    for (int day = 0; day < 200; day++) {
      work.run();
      server.advance(Duration.ofMinutes(2)); // le temps que la mémoire des clés se rafraîchisse
      keys().getKeys().forEach(k -> published.add(k.getKeyID()));
      var before = java.util.Set.copyOf(published);
      server.advance(Duration.ofDays(1));
      String key = SignedJWT.parse(token(c, Map.of("grant_type", "client_credentials")).expect(200).json().path("access_token").asText()).getHeader().getKeyID();
      assertThat(before).as("clé connue depuis au moins un jour").contains(key);
      used.add(key);
      assertThat(keys().getKeys()).hasSizeLessThanOrEqualTo(2);
    }
    assertThat(used).hasSizeBetween(2, 4);
    String old = token(c, Map.of("grant_type", "client_credentials")).json().path("access_token").asText();
    server.admin().api("POST", "/admin/keys", null).expect(204);
    assertThat(post(c, "/oauth/introspect", Map.of("token", old)).json().path("active").asBoolean()).isFalse();
    assertThatThrownBy(() -> new IDTokenValidator(new Issuer(server.address()), new ClientID(c.id()), JWSAlgorithm.RS256, keys()).validate(JWTParser.parse(old), null)).isInstanceOf(Exception.class);
  }
}
