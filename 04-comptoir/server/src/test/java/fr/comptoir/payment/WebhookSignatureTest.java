package fr.comptoir.payment;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class WebhookSignatureTest {
  private static final String SECRET = "secret";
  private static final byte[] BODY = "{\"a\":1}".getBytes(StandardCharsets.UTF_8);
  private static final Instant NOW = Instant.ofEpochSecond(1_700_000_000);

  @Test
  void accepteUneSignatureRecente() {
    var header = WebhookSignature.sign(SECRET, BODY, NOW);
    assertThat(WebhookSignature.isValid(SECRET, BODY, header, NOW)).isTrue();
    assertThat(WebhookSignature.isValid(SECRET, BODY, header, NOW.plusSeconds(300))).isTrue();
  }

  @Test
  void refuseToutLeReste() {
    var header = WebhookSignature.sign(SECRET, BODY, NOW);
    assertThat(WebhookSignature.isValid("autre", BODY, header, NOW)).isFalse();
    assertThat(WebhookSignature.isValid(SECRET, "{\"a\":2}".getBytes(StandardCharsets.UTF_8), header, NOW)).isFalse();
    assertThat(WebhookSignature.isValid(SECRET, BODY, header, NOW.plusSeconds(301))).isFalse();
    assertThat(WebhookSignature.isValid(SECRET, BODY, header, NOW.minusSeconds(301))).isFalse();
    // L'horodatage est signé lui aussi : le rafraîchir invalide la signature.
    assertThat(WebhookSignature.isValid(SECRET, BODY, header.replace("t=1700000000", "t=1700000001"), NOW)).isFalse();
    for (var bad : new String[] {null, "", "t=1,v1=", "v1=abc", header + "0", "t=99999999999999999999,v1=" + "0".repeat(64)}) {
      assertThat(WebhookSignature.isValid(SECRET, BODY, bad, NOW)).isFalse();
    }
  }

  @Test
  void suitLeFormatPublie() {
    // Valeur calculée séparément : printf '1700000000.{"a":1}' | openssl dgst -sha256 -hmac secret
    assertThat(WebhookSignature.sign(SECRET, BODY, NOW)).isEqualTo("t=1700000000,v1=49f24e537407743fa4a0242bb63b94b9a47ee99cbbe071ccd8a22550ae411686");
  }
}
