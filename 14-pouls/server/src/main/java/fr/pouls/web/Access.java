package fr.pouls.web;

import com.linecorp.armeria.common.Cookie;
import com.linecorp.armeria.common.HttpHeaderNames;
import com.linecorp.armeria.common.HttpMethod;
import com.linecorp.armeria.common.HttpRequest;
import com.linecorp.armeria.common.MediaType;
import com.linecorp.armeria.server.ServiceRequestContext;
import fr.pouls.State.Token;
import fr.pouls.StateFile;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Qui a le droit de quoi. La console s'ouvre avec le mot de passe du serveur, et garde un cookie signé. Les programmes
 * présentent un jeton, qui permet soit d'envoyer des mesures, soit de les lire, jamais de changer un réglage.
 */
public final class Access {
  private static final long SESSION = 30L * 86_400_000, WINDOW = 5 * 60_000;
  private static final int ATTEMPTS = 10;
  static final String COOKIE = "pouls";

  private final StateFile state;
  private final String password;
  private final boolean trustProxy;
  private final Clock clock;
  private final Map<String, ArrayDeque<Long>> failures = new HashMap<>();

  public Access(StateFile state, String password, boolean trustProxy, Clock clock) {
    this.state = state;
    this.password = password;
    this.trustProxy = trustProxy;
    this.clock = clock;
  }

  // Console

  public Cookie signIn(ServiceRequestContext ctx, HttpRequest request, String given) {
    var ip = address(ctx, request);
    long now = clock.millis();
    // L'essai est compté avant d'être jugé : des essais simultanés ne passent pas entre les mailles.
    synchronized (failures) {
      if (failures.size() > 10_000) failures.values().removeIf(q -> q.isEmpty() || q.peekLast() < now - WINDOW);
      var q = failures.computeIfAbsent(ip, k -> new ArrayDeque<>());
      while (!q.isEmpty() && q.peekFirst() < now - WINDOW) q.removeFirst();
      if (q.size() >= ATTEMPTS) throw new Problem(429, "TOO_MANY", "Trop d'essais. Réessayez dans cinq minutes.");
      q.addLast(now);
    }
    if (given == null || !MessageDigest.isEqual(sha(given), sha(password))) throw new Problem(401, "WRONG", "Ce n'est pas le bon mot de passe.");
    synchronized (failures) { failures.remove(ip); }
    var expiry = Long.toString(now + SESSION);
    return cookie(request, expiry + "." + sign(expiry), SESSION / 1000);
  }

  public Cookie signOut(HttpRequest request) { return cookie(request, "", 0); }

  private Cookie cookie(HttpRequest request, String value, long seconds) {
    return Cookie.secureBuilder(COOKIE, value).path("/").httpOnly(true).sameSite("Strict").maxAge(seconds).secure(trustProxy && "https".equals(request.headers().get("x-forwarded-proto"))).build();
  }

  /** Le mot de passe entre dans la signature : le changer ferme toutes les sessions. */
  private String sign(String expiry) {
    try {
      var mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec((state.get().cookieKey() + "\n" + password).getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
      return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(expiry.getBytes(StandardCharsets.UTF_8)));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  public boolean signedIn(HttpRequest request) {
    for (var c : request.headers().cookies()) {
      if (!c.name().equals(COOKIE)) continue;
      var parts = c.value().split("\\.");
      if (parts.length == 2 && parts[0].matches("\\d{1,18}") && MessageDigest.isEqual(parts[1].getBytes(StandardCharsets.UTF_8), sign(parts[0]).getBytes(StandardCharsets.UTF_8)) && Long.parseLong(parts[0]) > clock.millis()) return true;
    }
    return false;
  }

  public void requireConsole(HttpRequest request) {
    if (!signedIn(request)) throw new Problem(401, "SIGNED_OUT", "Connectez-vous d'abord.");
    // Un formulaire d'un autre site ne peut pas annoncer du JSON.
    if (request.method() != HttpMethod.GET && (request.contentType() == null || !request.contentType().is(MediaType.JSON))) throw new Problem(415, "JSON", "Le corps doit être du JSON.");
  }

  // Programmes

  public void requireReader(HttpRequest request) { if (!signedIn(request)) requireToken(request, false); }
  public void requireWriter(HttpRequest request) { requireToken(request, true); }

  private void requireToken(HttpRequest request, boolean write) {
    var header = request.headers().get(HttpHeaderNames.AUTHORIZATION, "");
    String given = null;
    if (header.regionMatches(true, 0, "Bearer ", 0, 7)) given = header.substring(7).strip();
    else if (header.regionMatches(true, 0, "Basic ", 0, 6)) {
      // Pour les outils qui ne savent présenter qu'un nom et un mot de passe : le jeton est le mot de passe.
      try { var pair = new String(Base64.getDecoder().decode(header.substring(6).strip()), StandardCharsets.UTF_8); given = pair.substring(pair.indexOf(':') + 1); } catch (IllegalArgumentException e) { /* illisible */ }
    }
    Token token = null;
    if (given != null) { var hash = hash(given); token = state.get().tokens().stream().filter(t -> t.hash().equals(hash)).findFirst().orElse(null); }
    if (token == null) throw new Problem(401, "TOKEN", "Jeton absent ou inconnu.");
    if (token.write() != write) throw new Problem(403, "TOKEN", token.write() ? "Ce jeton permet d'envoyer des mesures, pas de les lire." : "Ce jeton permet de lire les mesures, pas d'en envoyer.");
  }

  static String hash(String token) { return HexFormat.of().formatHex(sha(token)); }
  private static byte[] sha(String text) {
    try { return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)); } catch (GeneralSecurityException e) { throw new IllegalStateException(e); }
  }

  private String address(ServiceRequestContext ctx, HttpRequest request) {
    var forwarded = trustProxy ? request.headers().get("x-forwarded-for") : null;
    if (forwarded != null) { var all = forwarded.split(","); return all[all.length - 1].strip(); }
    return ctx.remoteAddress().getAddress().getHostAddress();
  }
}
