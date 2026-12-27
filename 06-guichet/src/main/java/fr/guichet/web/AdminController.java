package fr.guichet.web;

import fr.guichet.UserError;
import fr.guichet.org.Agent;
import fr.guichet.org.Organisations;
import fr.guichet.org.Organisations.Settings;
import fr.guichet.org.Organisations.Target;
import fr.guichet.sla.BusinessCalendar.Hours;
import fr.guichet.ticket.Priority;
import jakarta.servlet.http.HttpServletResponse;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

@Controller
class AdminController {
  private final Organisations organisations;
  private final Display show;

  AdminController(Organisations organisations, Display show) {
    this.organisations = organisations;
    this.show = show;
  }

  // Équipe

  @GetMapping("/equipe")
  String team(@AuthenticationPrincipal Agent agent, Model model) {
    model.addAttribute("members", organisations.members(agent.orgId()));
    return "team";
  }

  @PostMapping("/equipe/invitation")
  String invite(@AuthenticationPrincipal Agent agent, @RequestParam(defaultValue = "false") boolean admin, RedirectAttributes flash) {
    flash.addFlashAttribute("link", ServletUriComponentsBuilder.fromCurrentContextPath().path("/invitation/" + organisations.invite(agent, admin)).toUriString());
    return "redirect:/equipe";
  }

  @PostMapping("/equipe/{id}")
  String activate(@AuthenticationPrincipal Agent agent, @PathVariable long id, @RequestParam boolean active, RedirectAttributes flash) {
    try {
      organisations.setActive(agent, id, active);
    } catch (UserError e) {
      flash.addFlashAttribute("error", e.getMessage());
    }
    return "redirect:/equipe";
  }

  // Réglages. Les champs gardent le texte saisi, pour pouvoir le réafficher tel quel en cas d'erreur.

  @GetMapping("/reglages")
  String settings(@AuthenticationPrincipal Agent agent, Model model) {
    var s = organisations.settings(agent.orgId());
    var fields = new HashMap<String, String>();
    fields.put("zone", s.zone().getId());
    fields.put("holidays", s.holidays().stream().map(LocalDate::toString).collect(Collectors.joining("\n")));
    s.week().forEach((day, h) -> {
      fields.put("opens-" + day, show.time(h.opens()));
      fields.put("closes-" + day, show.time(h.closes()));
    });
    s.targets().forEach((p, t) -> {
      fields.put("response-" + p, show.hours(t.responseMinutes()));
      fields.put("resolution-" + p, show.hours(t.resolutionMinutes()));
    });
    return settingsPage(model, fields);
  }

  @PostMapping("/reglages")
  String save(@AuthenticationPrincipal Agent agent, @RequestParam Map<String, String> fields, Model model, HttpServletResponse response, RedirectAttributes flash) {
    try {
      organisations.save(agent, read(fields));
      flash.addFlashAttribute("saved", true);
      return "redirect:/reglages";
    } catch (UserError e) {
      model.addAttribute("error", e.getMessage());
      response.setStatus(422);
      return settingsPage(model, fields);
    }
  }

  private static String settingsPage(Model model, Map<String, String> fields) {
    model.addAttribute("fields", fields);
    model.addAttribute("days", DayOfWeek.values());
    model.addAttribute("priorities", Priority.values());
    model.addAttribute("zones", new TreeSet<>(ZoneId.getAvailableZoneIds()).stream().filter(z -> z.matches("(Africa|America|Antarctica|Asia|Atlantic|Australia|Europe|Indian|Pacific)/.*|UTC")).toList());
    return "settings";
  }

  private Settings read(Map<String, String> fields) {
    var week = new EnumMap<DayOfWeek, Hours>(DayOfWeek.class);
    for (var day : DayOfWeek.values()) {
      var opens = field(fields, "opens-" + day);
      var closes = field(fields, "closes-" + day);
      if (opens.isEmpty() && closes.isEmpty()) continue;
      try {
        week.put(day, new Hours(minutes(opens), minutes(closes)));
      } catch (IllegalArgumentException e) {
        throw new UserError(show.day(day) + " : indiquez une ouverture et une fermeture valides, par exemple 09:00 et 18:00.");
      }
    }
    if (week.isEmpty()) throw new UserError("Ouvrez au moins un jour par semaine.");

    var holidays = new TreeSet<LocalDate>();
    for (var line : field(fields, "holidays").split("\\s+")) {
      if (line.isEmpty()) continue;
      try {
        holidays.add(LocalDate.parse(line));
      } catch (DateTimeParseException e) {
        throw new UserError("Date de fermeture invalide : « " + line + " ». Utilisez le format 2026-12-25.");
      }
    }
    if (holidays.size() > 200) throw new UserError("200 dates de fermeture au plus.");

    var targets = new EnumMap<Priority, Target>(Priority.class);
    for (var p : Priority.values()) {
      var target = new Target(duration(fields, "response-" + p), duration(fields, "resolution-" + p));
      if (target.responseMinutes() > target.resolutionMinutes()) throw new UserError("Priorité " + p.label().toLowerCase(Locale.FRENCH) + " : la réponse ne peut pas être due après la résolution.");
      targets.put(p, target);
    }
    try {
      return new Settings(ZoneId.of(field(fields, "zone")), week, holidays, targets);
    } catch (DateTimeException e) {
      throw new UserError("Fuseau horaire inconnu.");
    }
  }

  private static String field(Map<String, String> fields, String name) {
    return fields.getOrDefault(name, "").strip();
  }

  private static int minutes(String time) {
    if (!time.matches("\\d{1,2}:\\d{2}")) throw new IllegalArgumentException(time);
    int hours = Integer.parseInt(time.substring(0, time.indexOf(':')));
    int minutes = Integer.parseInt(time.substring(time.indexOf(':') + 1));
    if (hours > 24 || minutes > 59) throw new IllegalArgumentException(time);
    return hours * 60 + minutes;
  }

  private static int duration(Map<String, String> fields, String name) {
    var text = field(fields, name).replace(',', '.');
    if (text.matches("\\d{1,3}(\\.\\d{1,2})?")) {
      int minutes = new BigDecimal(text).multiply(BigDecimal.valueOf(60)).setScale(0, RoundingMode.HALF_UP).intValue();
      if (minutes >= 1) return minutes;
    }
    throw new UserError("Les délais s'expriment en heures ouvrées, par exemple 4 ou 1,5.");
  }
}
