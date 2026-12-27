package fr.guichet.web;

import fr.guichet.org.Organisations;
import fr.guichet.ticket.Tickets;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/** Pages du demandeur, sans compte : le formulaire de l'organisation et le lien secret de suivi. */
@Controller
class RequesterController {
  record Request(
      @NotBlank(message = "Indiquez votre nom.") @Size(max = 80, message = "Votre nom est trop long.") String name,
      @NotBlank(message = "Adresse e-mail invalide.") @Email(message = "Adresse e-mail invalide.") @Size(max = 254, message = "Adresse e-mail invalide.") String email,
      @NotBlank(message = "Résumez votre demande en un sujet.") @Size(max = 150, message = "Le sujet est trop long.") String subject,
      @NotBlank(message = "Décrivez votre demande.") @Size(max = 10_000, message = "Le message est trop long.") String body) {}

  record Message(@NotBlank(message = "Écrivez un message.") @Size(max = 10_000, message = "Le message est trop long.") String body) {}

  private final Organisations organisations;
  private final Tickets tickets;

  RequesterController(Organisations organisations, Tickets tickets) {
    this.organisations = organisations;
    this.tickets = tickets;
  }

  @GetMapping("/o/{slug}")
  String form(@PathVariable String slug, Model model) {
    model.addAttribute("organisation", organisations.get(organisations.idOf(slug)));
    model.addAttribute("form", new Request("", "", "", ""));
    return "request";
  }

  @PostMapping("/o/{slug}")
  String submit(@PathVariable String slug, @Valid @ModelAttribute("form") Request form, BindingResult result, Model model, HttpServletResponse response, RedirectAttributes flash) {
    long orgId = organisations.idOf(slug);
    if (result.hasErrors()) {
      model.addAttribute("organisation", organisations.get(orgId));
      model.addAttribute("error", Pages.firstError(result));
      response.setStatus(422);
      return "request";
    }
    var created = tickets.create(orgId, form.name().strip(), form.email().strip(), form.subject().strip(), form.body().strip());
    flash.addFlashAttribute("created", true);
    return "redirect:/suivi/" + created.token();
  }

  @GetMapping("/suivi/{token}")
  String follow(@PathVariable String token, Model model) {
    if (!model.containsAttribute("form")) model.addAttribute("form", new Message(""));
    return tracking(token, model);
  }

  @PostMapping("/suivi/{token}")
  String answer(@PathVariable String token, @Valid @ModelAttribute("form") Message form, BindingResult result, Model model, HttpServletResponse response) {
    if (result.hasErrors()) {
      model.addAttribute("error", Pages.firstError(result));
      response.setStatus(422);
      return tracking(token, model);
    }
    tickets.followUp(tickets.locate(token), form.body().strip());
    return "redirect:/suivi/" + token;
  }

  private String tracking(String token, Model model) {
    var at = tickets.locate(token);
    model.addAttribute("organisation", organisations.get(at.orgId()));
    model.addAttribute("ticket", tickets.get(at));
    model.addAttribute("thread", tickets.publicThread(at));
    model.addAttribute("token", token);
    return "tracking";
  }
}
