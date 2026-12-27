package fr.sesame.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CryptoTest {
  @Test
  void computesTheCodesOfTheStandard() {
    byte[] secret = "12345678901234567890".getBytes(StandardCharsets.US_ASCII); // RFC 6238, annexe B
    Map.of(59L, "287082", 1111111109L, "081804", 1111111111L, "050471", 1234567890L, "005924", 2000000000L, "279037", 20000000000L, "353130")
      .forEach((time, code) -> assertThat(Totp.code(secret, time / 30)).isEqualTo(code));
    assertThat(Totp.base32(secret)).isEqualTo("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ");
    assertThat(Totp.base32("foobar".getBytes(StandardCharsets.US_ASCII))).isEqualTo("MZXW6YTBOI");
    Instant now = Instant.ofEpochSecond(1111111111L);
    long step = Totp.match(secret, "050471", now, 0);
    assertThat(step).isEqualTo(1111111111L / 30);
    assertThat(Totp.match(secret, "050471", now, step)).as("déjà servi").isEqualTo(-1);
    assertThat(Totp.match(secret, "050471", now.plusSeconds(90), 0)).as("trop vieux").isEqualTo(-1);
  }

  @Test
  void hashesPasswords() {
    String hash = Passwords.hash("un café crème");
    assertThat(hash).startsWith("$argon2id$v=19$m=19456,t=2,p=1$");
    assertThat(Passwords.matches("un café crème", hash)).isTrue();
    assertThat(Passwords.matches("un cafe\u0301 cre\u0300me", hash)).as("accents décomposés").isTrue();
    assertThat(Passwords.matches("un cafe creme", hash)).isFalse();
    assertThat(Passwords.matches("personne n'a ce mot de passe", null)).isFalse();
    assertThat(Passwords.weakness("aaaaaaaaaaaaaa", "a@b.fr")).isNotNull();
    assertThat(Passwords.weakness("camille-2026", "Camille@b.fr")).isNotNull();
    assertThat(Passwords.weakness("cheval agrafe pile", "camille@b.fr")).isNull();
  }

  @Test
  void sealsForOnePlaceOnly() {
    var vault = new Crypto.Vault(new byte[32]);
    byte[] sealed = vault.seal(new byte[] {1, 2, 3}, "totp a");
    assertThat(vault.open(sealed, "totp a")).containsExactly(1, 2, 3);
    assertThatThrownBy(() -> vault.open(sealed, "totp b")).isInstanceOf(IllegalStateException.class);
    sealed[14] ^= 1;
    assertThatThrownBy(() -> vault.open(sealed, "totp a")).isInstanceOf(IllegalStateException.class);
  }

  @Test
  void neverBelievesTheAlgorithmOfAToken() throws Exception {
    var g = KeyPairGenerator.getInstance("RSA");
    g.initialize(2048);
    var pair = g.generateKeyPair();
    String token = Jwt.sign("JWT", Map.of("sub", "moi"), "k", pair.getPrivate());
    assertThat(Jwt.read(token, id -> id.equals("k") ? pair.getPublic() : null)).isPresent();
    String[] parts = token.split("\\.");
    String none = Crypto.base64("{\"alg\":\"none\",\"kid\":\"k\"}".getBytes(StandardCharsets.UTF_8)), hmac = Crypto.base64("{\"alg\":\"HS256\",\"kid\":\"k\"}".getBytes(StandardCharsets.UTF_8));
    for (String bad : new String[] {none + "." + parts[1] + ".", none + "." + parts[1] + "." + parts[2], hmac + "." + parts[1] + "." + parts[2], parts[0] + "." + Crypto.base64("{\"sub\":\"toi\"}".getBytes(StandardCharsets.UTF_8)) + "." + parts[2], "", "..", "a.b", "é.é.é", token + "."})
      assertThat(Jwt.read(bad, id -> pair.getPublic())).as(bad).isEmpty();
  }
}
