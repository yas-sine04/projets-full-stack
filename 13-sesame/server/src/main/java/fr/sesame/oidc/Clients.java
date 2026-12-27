package fr.sesame.oidc;

import fr.sesame.crypto.Crypto;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.net.URLDecoder;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.jdbi.v3.core.Handle;

public final class Clients {
  private static final Set<String> LOOPBACK = Set.of("127.0.0.1", "[::1]");
  private static final Set<String> FORBIDDEN = Set.of("javascript", "data", "vbscript", "file", "blob", "about", "ftp", "ws", "wss");

  /** Une application. secret : empreinte, ou null pour une application publique. */
  public record Client(String id, String name, byte[] secret, List<String> redirectUris, List<String> logoutUris, String noticeUri, String audience,
      boolean service, boolean device, boolean trusted, boolean strong, boolean everyone, Instant createdAt) {}

  private Clients() {}

  public static Optional<Client> find(Handle h, String id) { return id == null ? Optional.empty() : h.createQuery("SELECT * FROM clients WHERE id = :id").bind("id", id).mapTo(Client.class).findOne(); }

  public static boolean open(Handle h, Client c, UUID user) {
    return c.everyone || h.createQuery("SELECT EXISTS (SELECT 1 FROM client_groups cg JOIN members m ON m.group_id = cg.group_id WHERE cg.client_id = :client AND m.user_id = :user)").bind("client", c.id).bind("user", user).mapTo(boolean.class).one();
  }

  /** Raison du refus d'une adresse de retour, ou null. */
  public static String problem(String address) {
    try {
      URI u = new URI(address);
      String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
      if (address.length() > 500 || !u.isAbsolute() || FORBIDDEN.contains(scheme)) return "adresse refusée";
      if (u.getRawFragment() != null || address.contains("#")) return "une adresse ne doit pas contenir de #";
      if (u.getUserInfo() != null) return "adresse refusée";
      if (scheme.equals("https")) return u.getHost() == null ? "adresse incomplète" : null;
      if (scheme.equals("http")) return u.getHost() != null && (LOOPBACK.contains(u.getHost()) || u.getHost().equals("localhost")) ? null : "https est obligatoire, sauf pour localhost";
      // Application installée : un nom de domaine à l'envers, que personne d'autre ne prendra par hasard.
      return scheme.contains(".") ? null : "un schéma d'application doit ressembler à fr.exemple.app:/retour";
    } catch (URISyntaxException e) {
      return "adresse illisible";
    }
  }

  /** Égalité stricte. Seul le port varie pour un programme local, qui prend celui qu'il trouve (RFC 8252, § 7.3). */
  static boolean accepts(List<String> known, String address) {
    if (address == null) return false;
    if (known.contains(address)) return true;
    String asked = withoutPort(address);
    return asked != null && known.stream().anyMatch(k -> asked.equals(withoutPort(k)));
  }

  private static String withoutPort(String address) {
    try {
      URI u = new URI(address);
      if (!"http".equals(u.getScheme()) || u.getHost() == null || !LOOPBACK.contains(u.getHost()) || u.getUserInfo() != null || u.getRawFragment() != null) return null;
      return u.getHost() + u.getRawPath() + "?" + u.getRawQuery();
    } catch (URISyntaxException e) {
      return null;
    }
  }

  record Presented(String id, String secret, boolean header) {}

  /** Identité présentée par l'application, dans l'en-tête ou dans le formulaire, mais pas les deux. Null si elle est mal formée. */
  static Presented presented(String authorization, String id, String secret) {
    if (authorization == null) return id == null ? null : new Presented(id, secret, false);
    if (!authorization.regionMatches(true, 0, "Basic ", 0, 6) || secret != null) return null;
    try {
      String[] pair = new String(Base64.getDecoder().decode(authorization.substring(6).strip()), StandardCharsets.UTF_8).split(":", 2);
      if (pair.length != 2) return null;
      Presented p = new Presented(URLDecoder.decode(pair[0], StandardCharsets.UTF_8), URLDecoder.decode(pair[1], StandardCharsets.UTF_8), true);
      return id == null || id.equals(p.id) ? p : null;
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  static boolean authentic(Client c, Presented p) {
    if (c.secret == null) return p.secret == null || p.secret.isEmpty();
    return p.secret != null && Crypto.same(c.secret, Crypto.hash(p.secret));
  }
}
