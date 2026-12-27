package fr.comptoir.payment;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** En-tête « t=horodatage,v1=signature », où la signature est le HMAC-SHA256 de « horodatage.corps ». */
final class WebhookSignature {
  private static final Duration TOLERANCE = Duration.ofMinutes(5);
  private static final Pattern HEADER = Pattern.compile("t=(\\d{1,12}),v1=([0-9a-f]{64})");

  private WebhookSignature() {}

  static String sign(String secret, byte[] body, Instant at) {
    long seconds = at.getEpochSecond();
    return "t=" + seconds + ",v1=" + HexFormat.of().formatHex(hmac(secret, seconds, body));
  }

  static boolean isValid(String secret, byte[] body, String header, Instant now) {
    var match = HEADER.matcher(header == null ? "" : header);
    if (!match.matches()) return false;
    long seconds = Long.parseLong(match.group(1));
    // Un message intercepté ne peut pas être rejoué longtemps après.
    if (Math.abs(now.getEpochSecond() - seconds) > TOLERANCE.toSeconds()) return false;
    return MessageDigest.isEqual(hmac(secret, seconds, body), HexFormat.of().parseHex(match.group(2)));
  }

  private static byte[] hmac(String secret, long seconds, byte[] body) {
    try {
      var mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
      mac.update((seconds + ".").getBytes(StandardCharsets.UTF_8));
      return mac.doFinal(body);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }
}
