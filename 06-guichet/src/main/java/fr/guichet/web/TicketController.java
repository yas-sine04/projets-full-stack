package fr.guichet.web;

import fr.guichet.UserError;
import fr.guichet.org.Agent;
import fr.guichet.org.Organisations;
import fr.guichet.ticket.Priority;
import fr.guichet.ticket.Status;
import fr.guichet.ticket.Tickets;
import fr.guichet.ticket.Tickets.Filter;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.util.Arrays;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

/** Écrans de l'équipe. Chaque envoi répond par une redirection : recharger la page ne renvoie jamais un message. */
@Controller
@RequestMapping("/demandes")
class TicketController {
  private static final int MAX_BODY = 10_000;
  private static final String ALL = "toutes";

  private final Tickets tickets;
  private final Organisations organisations;
  private final Clock clock;

  TicketController(Tickets tickets, Organisations organisations, Clock clock) {
    this.tickets = tickets;
    this.organisations = organisations;
    this.clock = clock;
  }

  @GetMapping
  String list(@AuthenticationPrincipal Agent agent, @RequestParam(defaultValue = "OPEN") String etat, @RequestParam(defaultValue = "") String pour,
      @RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "0") int page, Model model) {
    // Une valeur inconnue dans l'adresse équivaut à « toutes ».
    var status = Arrays.stream(Status.values()).filter(s -> s.name().equals(etat)).findFirst().orElse(null);
    var search = q.length() > 200 ? q.substring(0, 200) : q;
    model.addAttribute("results", tickets.list(agent, new Filter(status, pour, search, page)));
    model.addAttribute("counts", tickets.counts(agent));
    model.addAttribute("organisation", organisations.get(agent.orgId()));
    model.addAttribute("now", clock.instant());
    model.addAttribute("statuses", Status.values());
    model.addAttribute("etat", status == null ? ALL : status.name());
    model.addAttribute("pour", pour);
    model.addAttribute("q", search);
    return "tickets";
  }

  @GetMapping("/{number}")
  String show(@AuthenticationPrincipal Agent agent, @PathVariable int number, Model model) {
    var ticket = tickets.get(agent, number);
    var thread = tickets.thread(agent, ticket.id());
    model.addAttribute("ticket", ticket);
    model.addAttribute("thread", thread);
    model.addAttribute("lastSeen", thread.getLast().id());
    model.addAttribute("organisation", organisations.get(agent.orgId()));
    model.addAttribute("members", organisations.members(agent.orgId()).stream().filter(m -> m.active()).toList());
    model.addAttribute("statuses", Status.values());
    model.addAttribute("priorities", Priority.values());
    model.addAttribute("now", clock.instant());
    return "ticket";
  }

  @PostMapping("/{number}/reponse")
  String reply(@AuthenticationPrincipal Agent agent, @PathVariable int number, @RequestParam String body, @RequestParam Status next, @RequestParam long lastSeen,
      Model model, HttpServletResponse response) {
    try {
      tickets.reply(agent, number, text(body), next, lastSeen);
      return back(number);
    } catch (Tickets.Crossed e) {
      return again(agent, number, model, response, body, "Un autre message est arrivé pendant que vous écriviez. Relisez l'échange ; votre réponse n'est pas partie et vous attend ci-dessous.");
    } catch (UserError e) {
      return again(agent, number, model, response, body, e.getMessage());
    }
  }

  @PostMapping("/{number}/note")
  String note(@AuthenticationPrincipal Agent agent, @PathVariable int number, @RequestParam String body, Model model, HttpServletResponse response) {
    try {
      tickets.note(agent, number, text(body));
      return back(number);
    } catch (UserError e) {
      return again(agent, number, model, response, null, e.getMessage());
    }
  }

  @PostMapping("/{number}/prise")
  String take(@AuthenticationPrincipal Agent agent, @PathVariable int number, RedirectAttributes flash) {
    return attempt(number, flash, () -> tickets.take(agent, number));
  }

  @PostMapping("/{number}")
  String update(@AuthenticationPrincipal Agent agent, @PathVariable int number, @RequestParam int version, @RequestParam Status status, @RequestParam Priority priority,
      @RequestParam(required = false) Long assignee, RedirectAttributes flash) {
    return attempt(number, flash, () -> tickets.update(agent, number, version, status, priority, assignee));
  }

  @PostMapping("/{number}/lien")
  String renew(@AuthenticationPrincipal Agent agent, @PathVariable int number, RedirectAttributes flash) {
    var token = tickets.renewLink(agent, number);
    flash.addFlashAttribute("link", ServletUriComponentsBuilder.fromCurrentContextPath().path("/suivi/" + token).toUriString());
    return back(number);
  }

  private static String attempt(int number, RedirectAttributes flash, Runnable action) {
    try {
      action.run();
    } catch (UserError e) {
      flash.addFlashAttribute("error", e.getMessage());
    }
    return back(number);
  }

  /** Réaffiche la demande à jour sans perdre ce que l'agent a écrit. */
  private String again(Agent agent, int number, Model model, HttpServletResponse response, String draft, String error) {
    model.addAttribute("error", error);
    model.addAttribute("draft", draft);
    response.setStatus(422);
    return show(agent, number, model);
  }

  private static String text(String body) {
    if (body.isBlank()) throw new UserError("Écrivez un message.");
    if (body.length() > MAX_BODY) throw new UserError("Le message est trop long.");
    return body.strip();
  }

  private static String back(int number) {
    return "redirect:/demandes/" + number;
  }
}
