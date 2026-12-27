package fr.sesame.crypto;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

/** Jetons signés en RS256, le seul algorithme accepté : celui annoncé par un jeton n'est jamais cru. */
public final class Jwt {
  private static final ObjectMapper JSON = new ObjectMapper();

  private Jwt() {}

  public record Read(String type, JsonNode claims) {}

  public static String sign(String type, Map<String, ?> claims, String keyId, PrivateKey key) {
    try {
      String content = Crypto.base64(JSON.writeValueAsBytes(Map.of("alg", "RS256", "typ", type, "kid", keyId))) + "." + Crypto.base64(JSON.writeValueAsBytes(claims));
      Signature signature = Signature.getInstance("SHA256withRSA");
      signature.initSign(key);
      signature.update(content.getBytes(StandardCharsets.US_ASCII));
      return content + "." + Crypto.base64(signature.sign());
    } catch (GeneralSecurityException | JsonProcessingException e) {
      throw new IllegalStateException(e);
    }
  }

  /** Contenu du jeton si sa signature est bonne. La date et le destinataire restent à vérifier. */
  public static Optional<Read> read(String token, Function<String, PublicKey> keys) {
    try {
      String[] parts = token.split("\\.", -1);
      if (parts.length != 3) return Optional.empty();
      JsonNode header = JSON.readTree(Crypto.unbase64(parts[0]));
      if (!"RS256".equals(header.path("alg").asText()) || header.has("crit")) return Optional.empty();
      PublicKey key = keys.apply(header.path("kid").asText());
      if (key == null) return Optional.empty();
      Signature signature = Signature.getInstance("SHA256withRSA");
      signature.initVerify(key);
      signature.update((parts[0] + "." + parts[1]).getBytes(StandardCharsets.US_ASCII));
      if (!signature.verify(Crypto.unbase64(parts[2]))) return Optional.empty();
      return Optional.of(new Read(header.path("typ").asText(), JSON.readTree(Crypto.unbase64(parts[1]))));
    } catch (GeneralSecurityException | java.io.IOException | IllegalArgumentException e) {
      return Optional.empty();
    }
  }
}
