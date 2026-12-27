package fr.comptoir.account;

import java.io.Serializable;
import java.security.Principal;

/**
 * Personne connectée, telle que conservée dans la session. Ne pas la renvoyer en JSON : getName(), imposé par
 * Principal, y remplacerait le nom par l'identifiant.
 */
public record CurrentUser(long id, String email, String name, boolean admin) implements Principal, Serializable {
  @Override
  public String getName() {
    return Long.toString(id);
  }
}
