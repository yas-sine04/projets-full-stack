package fr.comptoir.account;

import fr.comptoir.web.ApiException;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
public class AccountService {
  private final AccountRepository accounts;
  private final PasswordEncoder passwords;
  private final String decoyHash;

  AccountService(AccountRepository accounts, PasswordEncoder passwords) {
    this.accounts = accounts;
    this.passwords = passwords;
    this.decoyHash = passwords.encode(UUID.randomUUID().toString());
  }

  public CurrentUser create(String email, String name, String password, boolean admin) {
    try {
      return accounts.saveAndFlush(new Account(email, name, passwords.encode(password), admin)).toUser();
    } catch (DataIntegrityViolationException e) {
      throw ApiException.conflict("EMAIL_TAKEN", "Un compte existe déjà avec cette adresse.");
    }
  }

  public CurrentUser authenticate(String email, String password) {
    Optional<Account> account = accounts.findByEmailIgnoreCase(email);
    // Un mot de passe est toujours vérifié : la durée de réponse ne révèle pas si le compte existe.
    boolean valid = passwords.matches(password, account.map(Account::passwordHash).orElse(decoyHash));
    return account.filter(a -> valid)
        .map(Account::toUser)
        .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "BAD_CREDENTIALS", "Adresse ou mot de passe incorrect."));
  }

  public boolean hasAdmin() {
    return accounts.existsByAdminTrue();
  }
}
