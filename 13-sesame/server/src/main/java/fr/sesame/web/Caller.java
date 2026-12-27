package fr.sesame.web;

import fr.sesame.Core;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;

/** D'où vient la demande. */
public record Caller(String ip, String agent, String cookie) {
  public static Caller of(Core core, HttpServletRequest r) {
    String ip = r.getRemoteAddr(), forwarded = r.getHeader("X-Forwarded-For");
    // Seule la dernière adresse a été écrite par notre proxy ; les précédentes viennent du client.
    if (core.trustProxy() && forwarded != null) ip = forwarded.substring(forwarded.lastIndexOf(',') + 1).strip();
    String agent = r.getHeader("User-Agent"), cookie = null;
    if (r.getCookies() != null) for (Cookie c : r.getCookies()) if (c.getName().equals(cookieName(core))) cookie = c.getValue();
    return new Caller(ip.length() > 64 ? ip.substring(0, 64) : ip, agent == null ? "" : agent.length() > 300 ? agent.substring(0, 300) : agent, cookie);
  }

  /** « __Host- » : le navigateur garantit https et qu'aucun sous-domaine n'a pu poser ce cookie. */
  public static String cookieName(Core core) { return core.secure() ? "__Host-sesame" : "sesame"; }

  public static String cookie(Core core, String value) {
    return cookieName(core) + "=" + (value == null ? "" : value) + "; Path=/; HttpOnly; SameSite=Lax" + (core.secure() ? "; Secure" : "") + "; Max-Age=" + (value == null ? 0 : 30 * 24 * 3600);
  }
}
