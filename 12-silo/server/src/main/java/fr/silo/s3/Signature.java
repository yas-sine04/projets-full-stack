package fr.silo.s3;

import fr.silo.core.Change.AccessKey;
import fr.silo.core.Checksums;
import fr.silo.core.Refused;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Signature version 4 d'Amazon : prouve que la demande vient du détenteur de la clé, sans jamais envoyer le secret. */
public final class Signature {
  private static final String ALGORITHM = "AWS4-HMAC-SHA256";
  private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);
  private static final Duration DRIFT = Duration.ofMinutes(15);
  static final String EMPTY = HexFormat.of().formatHex(Checksums.sha("SHA-256").digest());

  /** Demande vérifiée. payload : ce que le client a annoncé du corps ; le reste sert à vérifier les corps découpés. */
  record Verified(AccessKey key, String payload, byte[] signer, String stamp, String scope, String signature) {}

  private Signature() {}

  /** Demande telle que reçue. path : chemin déjà décodé. */
  record Call(String method, String path, Map<String, String> query, Function<String, String> header) {}

  static Verified verify(Call call, Function<String, AccessKey> keys, Instant now) {
    boolean inUrl = call.query.containsKey("X-Amz-Signature");
    Map<String, String> fields = new TreeMap<>();
    if (inUrl) {
      for (String f : List.of("Credential", "SignedHeaders", "Signature")) fields.put(f, call.query.getOrDefault("X-Amz-" + f, ""));
      if (!ALGORITHM.equals(call.query.get("X-Amz-Algorithm"))) throw denied("Cette façon de signer n'est pas prise en charge.");
    } else {
      String header = call.header.apply("authorization");
      if (header == null) throw denied("Une signature est nécessaire.");
      if (!header.startsWith(ALGORITHM + " ")) throw new Refused(400, "InvalidRequest", "Seule la signature version 4 est prise en charge.");
      for (String part : header.substring(ALGORITHM.length()).split(",")) {
        int cut = part.indexOf('=');
        if (cut > 0) fields.put(part.substring(0, cut).trim(), part.substring(cut + 1).trim());
      }
    }
    String[] credential = fields.getOrDefault("Credential", "").split("/");
    String signed = fields.getOrDefault("SignedHeaders", ""), given = fields.getOrDefault("Signature", "");
    if (credential.length < 5 || !credential[credential.length - 1].equals("aws4_request")) throw new Refused(400, "AuthorizationHeaderMalformed", "L'en-tête de signature est incomplet.");
    int n = credential.length;
    String id = String.join("/", Arrays.copyOf(credential, n - 4)), day = credential[n - 4], region = credential[n - 3], service = credential[n - 2];
    String stamp = inUrl ? call.query.getOrDefault("X-Amz-Date", "") : call.header.apply("x-amz-date");
    Instant when;
    try {
      when = Instant.from(STAMP.parse(stamp == null ? "" : stamp));
    } catch (DateTimeParseException e) {
      throw denied("La date de la demande manque ou est mal écrite.");
    }
    if (!stamp.startsWith(day)) throw denied("Les dates de la signature ne concordent pas.");
    if (inUrl) {
      long life;
      try { life = Long.parseLong(call.query.getOrDefault("X-Amz-Expires", "")); } catch (NumberFormatException e) { life = -1; }
      if (life < 1 || life > 604_800) throw new Refused(400, "AuthorizationQueryParametersError", "La durée d'un lien va d'une seconde à sept jours.");
      if (now.isAfter(when.plusSeconds(life))) throw denied("Ce lien a expiré.");
      if (when.isAfter(now.plus(DRIFT))) throw denied("Ce lien n'est pas encore valable.");
    } else if (Duration.between(when, now).abs().compareTo(DRIFT) > 0) {
      throw new Refused(403, "RequestTimeTooSkewed", "L'horloge du client et celle du serveur diffèrent trop.");
    }
    List<String> names = List.of(signed.split(";"));
    if (!names.contains("host")) throw denied("L'en-tête host doit être signé.");
    AccessKey key = keys.apply(id);
    if (key == null) throw new Refused(403, "InvalidAccessKeyId", "Cette clé d'accès n'existe pas.");
    String payload = inUrl ? "UNSIGNED-PAYLOAD" : call.header.apply("x-amz-content-sha256");
    if (payload == null) throw new Refused(400, "InvalidRequest", "L'en-tête x-amz-content-sha256 manque.");
    String scope = day + "/" + region + "/" + service + "/aws4_request";
    byte[] signer = signer(key.secret(), day, region, service);
    String expected = sign(signer, stamp, scope, canonical(call, names, payload));
    if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII), given.getBytes(StandardCharsets.US_ASCII))) {
      throw new Refused(403, "SignatureDoesNotMatch", "La signature ne correspond pas : vérifiez le secret, et que rien ne modifie la demande en chemin.");
    }
    return new Verified(key, payload, signer, stamp, scope, given);
  }

  private static String canonical(Call call, List<String> names, String payload) {
    StringBuilder text = new StringBuilder(call.method).append('\n').append(Uri.encode(call.path, true)).append('\n').append(Uri.canonical(call.query, "X-Amz-Signature")).append('\n');
    for (String name : names) {
      String value = call.header.apply(name);
      text.append(name).append(':').append(value == null ? "" : value.trim().replaceAll(" +", " ")).append('\n');
    }
    return text.append('\n').append(String.join(";", names)).append('\n').append(payload).toString();
  }

  private static String sign(byte[] signer, String stamp, String scope, String canonical) {
    return hex(hmac(signer, ALGORITHM + "\n" + stamp + "\n" + scope + "\n" + sha256(canonical.getBytes(StandardCharsets.UTF_8))));
  }

  /** Signature d'un morceau de corps, ou des en-têtes de fin, enchaînée à la précédente. */
  static String next(Verified v, String previous, String kind, String content) {
    return hex(hmac(v.signer, "AWS4-HMAC-SHA256-" + kind + "\n" + v.stamp + "\n" + v.scope + "\n" + previous + "\n" + (kind.equals("PAYLOAD") ? EMPTY + "\n" : "") + content));
  }

  /** Lien signé, utilisable par n'importe qui jusqu'à son expiration. */
  public static String link(AccessKey key, String method, String host, String path, Map<String, String> extra, long seconds, Instant now) {
    String stamp = STAMP.format(now), day = stamp.substring(0, 8), scope = day + "/us-east-1/s3/aws4_request";
    Map<String, String> query = new TreeMap<>(extra);
    query.put("X-Amz-Algorithm", ALGORITHM);
    query.put("X-Amz-Credential", key.id() + "/" + scope);
    query.put("X-Amz-Date", stamp);
    query.put("X-Amz-Expires", String.valueOf(seconds));
    query.put("X-Amz-SignedHeaders", "host");
    String signature = sign(signer(key.secret(), day, "us-east-1", "s3"), stamp, scope, canonical(new Call(method, path, query, n -> host), List.of("host"), "UNSIGNED-PAYLOAD"));
    return Uri.encode(path, true) + "?" + Uri.canonical(query, "") + "&X-Amz-Signature=" + signature;
  }

  private static byte[] signer(String secret, String day, String region, String service) {
    return hmac(hmac(hmac(hmac(("AWS4" + secret).getBytes(StandardCharsets.UTF_8), day), region), service), "aws4_request");
  }

  public static byte[] hmac(byte[] key, String text) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(key, "HmacSHA256"));
      return mac.doFinal(text.getBytes(StandardCharsets.UTF_8));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  static String sha256(byte[] bytes) { return hex(Checksums.sha("SHA-256").digest(bytes)); }
  static String hex(byte[] bytes) { return HexFormat.of().formatHex(bytes); }
  static Refused denied(String message) { return new Refused(403, "AccessDenied", message); }
}
