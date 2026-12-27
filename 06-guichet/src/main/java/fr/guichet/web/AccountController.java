package fr.guichet.web;

import fr.guichet.UserError;
import fr.guichet.org.Agent;
import fr.guichet.org.Organisations;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.nio.charset.StandardCharsets;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;

@Controller
class AccountController {
  record Registration(
      @NotBlank(message = "Donnez le nom de votre organisation.") @Size(max = 80, message = "Le nom de l'organisation est trop long.") String organisation,
      @NotBlank(message = "Indiquez votre nom.") @Size(max = 80, message = "Votre nom est trop long.") String name,
      @NotBlank(message = "Adresse e-mail invalide.") @Email(message = "Adresse e-mail invalide.") @Size(max = 254, message = "Adresse e-mail invalide.") String email,
      @NotNull(message = "Choisissez un mot de passe.") String password) {}

  record Joining(
      @NotBlank(message = "Indiquez votre nom.") @Size(max = 80, message = "Votre nom est trop long.") String name,
      @NotBlank(message = "Adresse e-mail invalide.") @Email(message = "Adresse e-mail invalide.") @Size(max = 254, message = "Adresse e-mail invalide.") String email,
      @NotNull(message = "Choisissez un mot de passe.") String password) {}

  private final Organisations organisations;
  private final HttpSessionSecurityContextRepository contexts = new HttpSessionSecurityContextRepository();

  AccountController(Organisations organisations) {
    this.organisations = organisations;
  }

  @GetMapping("/")
  String home(@AuthenticationPrincipal Agent agent) {
    return agent == null ? "home" : "redirect:/demandes";
  }

  @GetMapping("/connexion")
  String login(@AuthenticationPrincipal Agent agent) {
    return agent == null ? "login" : "redirect:/demandes";
  }

  @GetMapping("/inscription")
  String registration(Model model) {
    model.addAttribute("form", new Registration("", "", "", ""));
    return "register";
  }

  @PostMapping("/inscription")
  String register(@Valid @ModelAttribute("form") Registration form, BindingResult result, Model model, HttpServletRequest request, HttpServletResponse response) {
    try {
      check(result, form.password());
      signIn(organisations.register(form.organisation().strip(), "Europe/Paris", form.name().strip(), form.email().strip(), form.password()), request, response);
      return "redirect:/demandes";
    } catch (UserError e) {
      return refused(model, response, e, "register");
    }
  }

  @GetMapping("/invitation/{token}")
  String invitation(@PathVariable String token, Model model) {
    model.addAttribute("organisation", organisations.invitedTo(token));
    model.addAttribute("form", new Joining("", "", ""));
    return "join";
  }

  @PostMapping("/invitation/{token}")
  String join(@PathVariable String token, @Valid @ModelAttribute("form") Joining form, BindingResult result, Model model, HttpServletRequest request, HttpServletResponse response) {
    try {
      check(result, form.password());
      signIn(organisations.join(token, form.name().strip(), form.email().strip(), form.password()), request, response);
      return "redirect:/demandes";
    } catch (UserError e) {
      model.addAttribute("organisation", organisations.invitedTo(token));
      return refused(model, response, e, "join");
    }
  }

  private static String refused(Model model, HttpServletResponse response, UserError e, String view) {
    model.addAttribute("error", e.getMessage());
    response.setStatus(422);
    return view;
  }

  private static void check(BindingResult result, String password) {
    var error = Pages.firstError(result);
    if (error != null) throw new UserError(error);
    if (password.length() < 10) throw new UserError("Le mot de passe doit contenir au moins 10 caractères.");
    // Limite de BCrypt, exprimée en octets.
    if (password.getBytes(StandardCharsets.UTF_8).length > 72) throw new UserError("Le mot de passe est trop long.");
  }

  private void signIn(Agent agent, HttpServletRequest request, HttpServletResponse response) {
    // Nouvelle session : un identifiant imposé auparavant (fixation) devient inutile.
    var previous = request.getSession(false);
    if (previous != null) previous.invalidate();
    var context = SecurityContextHolder.createEmptyContext();
    context.setAuthentication(SecurityConfig.authenticated(agent));
    SecurityContextHolder.setContext(context);
    contexts.saveContext(context, request, response);
  }
}
