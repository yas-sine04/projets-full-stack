package fr.enclume.account;

import fr.enclume.ApiException;

/** Auteur d'une requête. account est null pour une visite anonyme ; canWrite est faux avec un jeton en lecture seule. */
public record Viewer(Account account, boolean viaToken, boolean canWrite) {
  public static final Viewer ANONYMOUS = new Viewer(null, false, false);

  public long id() {
    return account == null ? 0 : account.id();
  }

  public Account require() {
    if (account == null) throw new ApiException(401, "UNAUTHENTICATED", "Connectez-vous pour continuer.");
    return account;
  }

  /** Pour ce qu'un jeton volé ne doit pas permettre : créer d'autres jetons. */
  public Account requireSession() {
    require();
    if (viaToken) throw ApiException.forbidden("Cette action demande une connexion par mot de passe.");
    return account;
  }
}
