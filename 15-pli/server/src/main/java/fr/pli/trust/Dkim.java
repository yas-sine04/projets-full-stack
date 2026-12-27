package fr.pli.trust;

import fr.pli.mime.Headers;
import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.RSAPublicKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** La signature du domaine d'envoi (RFC 6376, RFC 8463). */
public final class Dkim {
  private Dkim() {}
  public enum Result { PASS, FAIL, NEUTRAL, TEMPERROR, PERMERROR }
  public record Check(Result result, String domain, String selector, String why) {}

  private static final List<String> SIGNED = List.of("from", "to", "cc", "subject", "date", "message-id", "in-reply-to", "references", "reply-to", "mime-version", "content-type", "content-transfer-encoding", "auto-submitted");

  static Map<String, String> tags(String s) {
    var out = new LinkedHashMap<String, String>();
    for (var t : s.split(";")) { int eq = t.indexOf('='); if (eq > 0 && out.put(t.substring(0, eq).strip(), t.substring(eq + 1).strip()) != null) return null; }
    return out;
  }

  public static List<Check> verify(byte[] raw, Dns dns, Instant now) {
    var headers = new Headers(raw, 0, raw.length);
    var out = new ArrayList<Check>();
    for (var f : headers.fields) if (f.name().equalsIgnoreCase("DKIM-Signature") && out.size() < 8) out.add(verify(raw, headers, f, dns, now));
    return out;
  }

  private static Check verify(byte[] raw, Headers headers, Headers.Field field, Dns dns, Instant now) {
    var t = tags(headers.latin(field));
    if (t == null) return new Check(Result.PERMERROR, "", "", "signature mal écrite");
    String d = t.getOrDefault("d", "").toLowerCase(Locale.ROOT), s = t.getOrDefault("s", ""), a = t.getOrDefault("a", "").toLowerCase(Locale.ROOT);
    try {
      if (!"1".equals(t.get("v")) || d.isEmpty() || s.isEmpty() || !t.containsKey("h") || !t.containsKey("b") || !t.containsKey("bh")) return new Check(Result.PERMERROR, d, s, "il manque un champ");
      if (!a.equals("rsa-sha256") && !a.equals("ed25519-sha256")) return new Check(Result.PERMERROR, d, s, "algorithme refusé : " + a);
      var names = List.of(t.get("h").toLowerCase(Locale.ROOT).replaceAll("\\s", "").split(":"));
      if (!names.contains("from")) return new Check(Result.PERMERROR, d, s, "l'expéditeur n'est pas signé");
      var identity = t.getOrDefault("i", "@" + d).toLowerCase(Locale.ROOT);
      identity = identity.substring(identity.lastIndexOf('@') + 1);
      if (!identity.equals(d) && !identity.endsWith("." + d)) return new Check(Result.PERMERROR, d, s, "identité hors du domaine");
      if (t.containsKey("x") && Long.parseLong(t.get("x")) < now.getEpochSecond()) return new Check(Result.FAIL, d, s, "signature expirée");
      // l= laisse n'importe qui ajouter du texte sous un message signé.
      if (t.containsKey("l")) return new Check(Result.FAIL, d, s, "seul le début du message est signé");
      var c = (t.getOrDefault("c", "simple/simple").toLowerCase(Locale.ROOT) + "/simple").split("/");

      Map<String, String> key = null;
      for (var r : dns.txt(s + "._domainkey." + d)) { var k = tags(r); if (k != null && k.containsKey("p") && (!k.containsKey("v") || k.get("v").equals("DKIM1"))) { key = k; break; } }
      if (key == null) return new Check(Result.PERMERROR, d, s, "clé introuvable");
      if (key.get("p").isEmpty()) return new Check(Result.PERMERROR, d, s, "clé révoquée");
      var type = key.getOrDefault("k", "rsa");
      if (!a.startsWith(type + "-") || key.containsKey("h") && !List.of(key.get("h").split("\\s*:\\s*")).contains("sha256")) return new Check(Result.PERMERROR, d, s, "clé d'un autre type");
      if (List.of(key.getOrDefault("t", "").split("\\s*:\\s*")).contains("s") && !identity.equals(d)) return new Check(Result.PERMERROR, d, s, "identité hors du domaine");
      var publicKey = publicKey(type, base64(key.get("p")));
      if (publicKey instanceof RSAPublicKey rsa && rsa.getModulus().bitLength() < 1024) return new Check(Result.PERMERROR, d, s, "clé trop courte");

      if (!MessageDigest.isEqual(bodyHash(raw, headers.end, c[1].equals("relaxed")), base64(t.get("bh")))) return new Check(Result.FAIL, d, s, "le message a été modifié");
      boolean ok = check(publicKey, type, signedHeaders(raw, headers, names, field, c[0].equals("relaxed")), base64(t.get("b")));
      return new Check(ok ? Result.PASS : Result.FAIL, d, s, ok ? null : "les en-têtes ont été modifiés");
    } catch (Dns.Unavailable e) {
      return new Check(Result.TEMPERROR, d, s, e.getMessage());
    } catch (GeneralSecurityException | IllegalArgumentException e) {
      return new Check(Result.PERMERROR, d, s, "signature ou clé illisible");
    }
  }

  private static byte[] base64(String s) { return Base64.getDecoder().decode(s.replaceAll("\\s", "")); }

  private static PublicKey publicKey(String type, byte[] der) throws GeneralSecurityException {
    if (type.equals("ed25519")) return KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(concat(java.util.HexFormat.of().parseHex("302a300506032b6570032100"), der)));
    try {
      return KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(der));
    } catch (GeneralSecurityException e) {
      // Certains publient la clé nue : deux entiers dans une séquence.
      if (der.length < 20 || der[0] != 0x30) throw e;
      int[] at = {0};
      length(der, at);
      var n = integer(der, at);
      return KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(n, integer(der, at)));
    }
  }
  private static int length(byte[] b, int[] at) {
    int n = b[at[0] + 1] & 0xff;
    at[0] += 2;
    if (n < 128) return n;
    int size = 0;
    for (int i = 0; i < (n & 127); i++) size = size << 8 | b[at[0]++] & 0xff;
    return size;
  }
  private static BigInteger integer(byte[] b, int[] at) throws GeneralSecurityException {
    if (at[0] + 2 > b.length || b[at[0]] != 2) throw new GeneralSecurityException();
    int n = length(b, at);
    if (n < 0 || at[0] + n > b.length) throw new GeneralSecurityException();
    at[0] += n;
    return new BigInteger(java.util.Arrays.copyOfRange(b, at[0] - n, at[0]));
  }

  private static boolean check(PublicKey key, String type, byte[] data, byte[] signature) throws GeneralSecurityException {
    var s = Signature.getInstance(type.equals("rsa") ? "SHA256withRSA" : "Ed25519");
    s.initVerify(key);
    s.update(type.equals("rsa") ? data : MessageDigest.getInstance("SHA-256").digest(data));
    return s.verify(signature);
  }

  static byte[] bodyHash(byte[] raw, int from, boolean relaxed) throws GeneralSecurityException {
    var out = new ByteArrayOutputStream(raw.length - from);
    int pendingLines = 0;
    for (int at = from; at < raw.length; ) {
      int stop = at;
      while (stop < raw.length && raw[stop] != '\n') stop++;
      int end = stop > at && raw[stop - 1] == '\r' ? stop - 1 : stop;
      if (relaxed) while (end > at && (raw[end - 1] == ' ' || raw[end - 1] == '\t')) end--;
      if (end == at) pendingLines++;
      else {
        for (; pendingLines > 0; pendingLines--) crlf(out);
        if (!relaxed) out.write(raw, at, end - at);
        else for (int i = at; i < end; i++) { if (raw[i] == ' ' || raw[i] == '\t') { out.write(' '); while (raw[i + 1] == ' ' || raw[i + 1] == '\t') i++; } else out.write(raw[i]); }
        crlf(out);
      }
      at = stop + 1;
    }
    if (!relaxed && out.size() == 0) crlf(out);
    return MessageDigest.getInstance("SHA-256").digest(out.toByteArray());
  }
  private static void crlf(ByteArrayOutputStream out) { out.write('\r'); out.write('\n'); }

  private static byte[] signedHeaders(byte[] raw, Headers headers, List<String> names, Headers.Field own, boolean relaxed) {
    var byName = new HashMap<String, List<Headers.Field>>();
    for (var f : headers.fields) if (f != own) byName.computeIfAbsent(f.name().toLowerCase(Locale.ROOT), n -> new ArrayList<>()).add(f);
    var out = new ByteArrayOutputStream();
    // Un en-tête répété se prend du bas vers le haut.
    for (var n : names) { var list = byName.get(n); if (list != null && !list.isEmpty()) out.writeBytes(canonical(raw, list.removeLast(), relaxed)); }
    var text = new String(raw, own.start(), own.end() - own.start(), StandardCharsets.ISO_8859_1);
    // Sa propre signature, vidée.
    int colon = text.indexOf(':');
    var emptied = (text.substring(0, colon + 1) + text.substring(colon + 1).replaceFirst("((?:^|;)\\s*b\\s*=)[^;]*", "$1")).getBytes(StandardCharsets.ISO_8859_1);
    var field = new Headers(emptied, 0, emptied.length).fields.getFirst();
    var last = canonical(emptied, field, relaxed);
    int n = last.length;
    while (n > 0 && (last[n - 1] == '\n' || last[n - 1] == '\r')) n--;
    out.write(last, 0, n);
    return out.toByteArray();
  }
  private static byte[] canonical(byte[] raw, Headers.Field f, boolean relaxed) {
    if (!relaxed) return java.util.Arrays.copyOfRange(raw, f.start(), f.end());
    var value = new String(raw, f.value(), f.end() - f.value(), StandardCharsets.ISO_8859_1).replaceAll("\\r?\\n", "").replaceAll("[ \\t]+", " ").strip();
    return (f.name().toLowerCase(Locale.ROOT) + ":" + value + "\r\n").getBytes(StandardCharsets.ISO_8859_1);
  }

  /** Le message, précédé de sa signature. */
  public static byte[] sign(byte[] raw, String domain, String selector, PrivateKey key, Instant now) {
    try {
      var headers = new Headers(raw, 0, raw.length);
      var names = new ArrayList<String>();
      for (var n : SIGNED) for (var f : headers.fields) if (f.name().equalsIgnoreCase(n)) names.add(n);
      // Compté une fois de trop : ajouter un second expéditeur ou un second objet casserait la signature.
      names.addAll(List.of("from", "subject"));
      var start = "DKIM-Signature: v=1; a=rsa-sha256; c=relaxed/relaxed;\r\n d=" + domain + "; s=" + selector + ";\r\n t=" + now.getEpochSecond() + "; h=" + String.join(":\r\n ", names) + ";\r\n bh=" + Base64.getEncoder().encodeToString(bodyHash(raw, headers.end, true)) + ";\r\n b=";
      var draft = concat((start + "\r\n").getBytes(StandardCharsets.US_ASCII), raw);
      var h = new Headers(draft, 0, draft.length);
      var s = Signature.getInstance("SHA256withRSA");
      s.initSign(key);
      s.update(signedHeaders(draft, h, names, h.fields.getFirst(), true));
      var value = Base64.getMimeEncoder(72, "\r\n ".getBytes(StandardCharsets.US_ASCII)).encodeToString(s.sign());
      return concat((start + value + "\r\n").getBytes(StandardCharsets.US_ASCII), raw);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("Signature impossible", e);
    }
  }
  static byte[] concat(byte[] a, byte[] b) { var out = java.util.Arrays.copyOf(a, a.length + b.length); System.arraycopy(b, 0, out, a.length, b.length); return out; }
}
