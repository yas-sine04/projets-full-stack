package fr.sesame.oidc;

import fr.sesame.account.Sessions.Session;
import fr.sesame.oidc.Clients.Client;
import fr.sesame.oidc.Requests.Request;
import java.util.List;

/** Ce qui manque encore avant de renvoyer la personne vers l'application. Sans base ni réseau, pour être essayé cas par cas. */
public enum Decision {
  LOGIN, FORBIDDEN, STRONGER, ENROLL, CONSENT, DONE;

  /**
   * @param open l'application est ouverte à cette personne
   * @param consented droits déjà accordés à l'application
   * @param allowed la personne vient de donner son accord
   */
  static Decision of(Request r, Client client, Session session, boolean open, List<String> consented, boolean allowed) {
    if (session == null) return LOGIN;
    boolean before = session.authenticatedAt().isBefore(r.createdAt());
    if (before && (r.prompt().contains("login") || r.prompt().contains("select_account"))) return LOGIN;
    if (r.maxAge() != null && session.authenticatedAt().isBefore(r.createdAt().minusSeconds(r.maxAge()))) return LOGIN;
    if (!open) return FORBIDDEN;
    if (client.strong() && !session.strong()) return session.second() ? STRONGER : ENROLL;
    if (allowed) return DONE;
    if (r.prompt().contains("consent")) return CONSENT;
    return client.trusted() || consented.containsAll(r.scopes()) ? DONE : CONSENT;
  }
}
