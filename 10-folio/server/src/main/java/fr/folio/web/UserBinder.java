package fr.folio.web;

import fr.folio.core.ApiException;
import fr.folio.store.Accounts.Account;
import io.micronaut.core.convert.ArgumentConversionContext;
import io.micronaut.core.type.Argument;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.bind.binders.TypedRequestArgumentBinder;
import jakarta.inject.Singleton;
import java.util.Optional;

/** Donne la personne connectée à toute action qui a un paramètre Account. Sans connexion, l'action n'est pas appelée. */
@Singleton
class UserBinder implements TypedRequestArgumentBinder<Account> {
  @Override
  public BindingResult<Account> bind(ArgumentConversionContext<Account> context, HttpRequest<?> request) {
    var account = request.getAttribute(Security.USER, Account.class).orElseThrow(() -> new ApiException(401, "UNAUTHENTICATED", "Connectez-vous pour continuer."));
    return () -> Optional.of(account);
  }

  @Override
  public Argument<Account> argumentType() {
    return Argument.of(Account.class);
  }
}
