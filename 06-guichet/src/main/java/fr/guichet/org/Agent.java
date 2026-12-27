package fr.guichet.org;

import java.io.Serializable;
import java.security.Principal;

/** Membre de l'équipe connecté, tel que conservé dans la session. */
public record Agent(long id, long orgId, String email, String displayName, boolean admin) implements Principal, Serializable {
  @Override
  public String getName() {
    return Long.toString(id);
  }
}
