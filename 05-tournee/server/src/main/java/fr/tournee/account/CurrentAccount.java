package fr.tournee.account;

import fr.tournee.ApiException;
import jakarta.enterprise.context.RequestScoped;

/** Compte à l'origine de la requête, renseigné par AccessFilter. */
@RequestScoped
public class CurrentAccount {
  private Long id;
  private String email;

  void set(long id, String email) {
    this.id = id;
    this.email = email;
  }

  boolean isPresent() {
    return id != null;
  }

  String email() {
    return email;
  }

  /** Identifiant du compte, ou erreur 401. */
  public long require() {
    if (id == null) throw new ApiException(401, "UNAUTHENTICATED", "Connectez-vous pour continuer.");
    return id;
  }
}
