package fr.guichet;

import fr.guichet.org.Agent;
import fr.guichet.org.Organisations;
import fr.guichet.ticket.Priority;
import fr.guichet.ticket.Status;
import fr.guichet.ticket.Tickets;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.stereotype.Component;

/** Organisation d'exemple, créée une seule fois si DEMO_DATA=true. */
@Component
@ConditionalOnBooleanProperty("guichet.demo-data")
class DemoData implements ApplicationRunner {
  static final String PASSWORD = "demo-guichet-2026";
  private final Organisations organisations;
  private final Tickets tickets;

  DemoData(Organisations organisations, Tickets tickets) {
    this.organisations = organisations;
    this.tickets = tickets;
  }

  @Override
  public void run(ApplicationArguments args) {
    Agent admin;
    try {
      admin = organisations.register("Atelier Vélo", "Europe/Paris", "Camille", "admin@demo.test", PASSWORD);
    } catch (UserError e) {
      return; // déjà créée
    }
    var agent = organisations.join(organisations.invite(admin, false), "Alex", "agent@demo.test", PASSWORD);
    long org = admin.orgId();
    tickets.create(org, "Nadia Lopez", "nadia@example.test", "Facture introuvable", "Bonjour, je ne retrouve pas la facture de ma révision de mars. Pouvez-vous me la renvoyer ?");
    int brakes = tickets.create(org, "Hugo Petit", "hugo@example.test", "Freins qui grincent après réparation", "Le frein avant grince depuis que j'ai récupéré le vélo hier.\nIl freine, mais le bruit est très fort.").number();
    int battery = tickets.create(org, "Inès Caron", "ines@example.test", "Batterie qui ne charge plus", "Le voyant reste rouge même après une nuit de charge.").number();
    int hours = tickets.create(org, "Paul Riva", "paul@example.test", "Horaires du samedi", "Êtes-vous ouverts samedi matin ?").number();
    tickets.update(agent, brakes, 0, Status.OPEN, Priority.URGENT, agent.id());
    tickets.note(agent, brakes, "Plaquettes changées hier : vérifier le rodage et l'alignement.");
    reply(agent, battery, "Bonjour Inès, pouvez-vous nous donner la référence inscrite sous la batterie ?", Status.WAITING);
    reply(admin, hours, "Bonjour Paul, oui, de 9 h à 12 h. À samedi !", Status.SOLVED);
  }

  private void reply(Agent by, int number, String body, Status next) {
    tickets.reply(by, number, body, next, Long.MAX_VALUE);
  }
}
