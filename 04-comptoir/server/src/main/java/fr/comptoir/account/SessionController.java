package fr.comptoir.account;

import fr.comptoir.web.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
class SessionController {
  record Login(@NotNull @Size(max = 254) String email, @NotNull @Size(max = 200) String password) {}

  record Registration(
      @NotBlank(message = "Adresse e-mail invalide.") @Email(message = "Adresse e-mail invalide.") @Size(max = 254) String email,
      @NotBlank(message = "Le nom est requis.") @Size(max = 80, message = "Le nom est trop long.") String name,
      @NotNull @Size(min = 10, max = 72, message = "Le mot de passe doit contenir entre 10 et 72 caractères.") String password) {}

  record UserView(long id, String email, String name, boolean admin) {}

  /** Session courante ; user est nul pour un visiteur. */
  record Session(UserView user) {
    static Session of(CurrentUser user) {
      return new Session(user == null ? null : new UserView(user.id(), user.email(), user.name(), user.admin()));
    }
  }

  private final AccountService accounts;
  private final AttemptLimiter limiter;
  private final SecurityContextRepository contexts;

  SessionController(AccountService accounts, AttemptLimiter limiter, SecurityContextRepository contexts) {
    this.accounts = accounts;
    this.limiter = limiter;
    this.contexts = contexts;
  }

  @GetMapping("/session")
  Session current(@AuthenticationPrincipal CurrentUser user) {
    return Session.of(user);
  }

  @PostMapping("/accounts")
  @ResponseStatus(HttpStatus.CREATED)
  Session register(@Valid @RequestBody Registration body, HttpServletRequest request, HttpServletResponse response) {
    limiter.check(request.getRemoteAddr());
    if (body.password().getBytes(StandardCharsets.UTF_8).length > 72) { // limite de BCrypt, exprimée en octets
      throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Le mot de passe est trop long.", "password");
    }
    return open(accounts.create(body.email().strip(), body.name().strip(), body.password(), false), request, response);
  }

  @PostMapping("/session")
  Session login(@Valid @RequestBody Login body, HttpServletRequest request, HttpServletResponse response) {
    limiter.check(request.getRemoteAddr());
    return open(accounts.authenticate(body.email().strip(), body.password()), request, response);
  }

  @DeleteMapping("/session")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void logout(HttpServletRequest request) {
    var session = request.getSession(false);
    if (session != null) session.invalidate();
    SecurityContextHolder.clearContext();
  }

  private Session open(CurrentUser user, HttpServletRequest request, HttpServletResponse response) {
    // Nouvelle session à chaque connexion : un identifiant imposé auparavant (fixation) devient inutile.
    var previous = request.getSession(false);
    if (previous != null) previous.invalidate();
    var roles = user.admin() ? List.of(new SimpleGrantedAuthority("ROLE_ADMIN")) : List.<SimpleGrantedAuthority>of();
    var context = SecurityContextHolder.createEmptyContext();
    context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(user, null, roles));
    SecurityContextHolder.setContext(context);
    contexts.saveContext(context, request, response);
    return Session.of(user);
  }
}
