package fr.guichet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import fr.guichet.org.Agent;
import fr.guichet.ticket.Entry;
import fr.guichet.ticket.Entry.Kind;
import fr.guichet.ticket.Priority;
import fr.guichet.ticket.Status;
import fr.guichet.ticket.Ticket;
import fr.guichet.ticket.Tickets;
import fr.guichet.ticket.Tickets.Filter;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class TicketsTest extends IntegrationTest {
  private long last(Agent agent, Ticket ticket) {
    return tickets.thread(agent, ticket.id()).getLast().id();
  }

  private Ticket reply(Agent agent, int number, Status next) {
    tickets.reply(agent, number, "Réponse", next, last(agent, tickets.get(agent, number)));
    return tickets.get(agent, number);
  }

  // Délais : par défaut 4 h ouvrées pour répondre, 27 h (3 jours) pour résoudre.

  @Test
  void fixeLesEcheancesEnHeuresOuvrees() {
    var admin = organisation("Alpha");
    clock.set("2026-03-06T16:00"); // vendredi
    ticket(admin, "Panne");
    var t = tickets.get(admin, 1);
    assertThat(t.responseDueAt()).isEqualTo(paris("2026-03-09T11:00"));
    assertThat(t.resolutionDueAt()).isEqualTo(paris("2026-03-11T16:00"));
    assertThat(t.nextDueAt()).isEqualTo(t.responseDueAt());
  }

  @Test
  void leDelaiSArretePendantQuOnAttendLeDemandeur() {
    var admin = organisation("Alpha");
    var created = ticket(admin, "Panne"); // lundi 10 h, à résoudre jeudi 10 h
    clock.set("2026-03-02T12:00");
    var waiting = reply(admin, 1, Status.WAITING); // 2 h consommées
    assertThat(waiting.nextDueAt()).isNull();
    assertThat(waiting.usedSeconds()).isEqualTo(7200);
    assertThat(waiting.assigneeId()).isEqualTo(admin.id());

    clock.set("2026-03-10T17:00"); // mardi de la semaine suivante
    tickets.followUp(tickets.locate(created.token()), "Voici la référence");
    var open = tickets.get(admin, 1);
    assertThat(open.status()).isEqualTo(Status.OPEN);
    // Il reste 25 h : 1 h mardi, 9 h mercredi, 9 h jeudi, 6 h vendredi.
    assertThat(open.nextDueAt()).isEqualTo(paris("2026-03-13T15:00"));
  }

  @Test
  void changerLaPrioriteGardeLeTempsDejaConsomme() {
    var admin = organisation("Alpha");
    ticket(admin, "Panne");
    clock.set("2026-03-02T13:00");
    tickets.update(admin, 1, 0, Status.OPEN, Priority.URGENT, null); // 1 h pour répondre, 4 h pour résoudre
    var t = tickets.get(admin, 1);
    assertThat(t.responseDueAt()).isEqualTo(paris("2026-03-02T11:00"));
    assertThat(t.resolutionDueAt()).isEqualTo(paris("2026-03-02T14:00"));
    assertThat(tickets.counts(admin).late()).isEqualTo(1);

    clock.advance(Duration.ofMinutes(30));
    reply(admin, 1, Status.WAITING);
    tickets.update(admin, 1, 2, Status.OPEN, Priority.URGENT, admin.id());
    assertThat(tickets.get(admin, 1).resolutionDueAt()).isEqualTo(paris("2026-03-02T14:00")); // 3 h 30 consommées
  }

  @Test
  void unDelaiEpuiseResteEnRetardApresUneRelance() {
    var admin = organisation("Alpha");
    var created = ticket(admin, "Panne");
    clock.set("2026-03-12T10:00"); // bien au-delà des 27 h
    reply(admin, 1, Status.SOLVED);
    clock.set("2026-03-13T10:00");
    tickets.followUp(tickets.locate(created.token()), "Toujours en panne");
    assertThat(tickets.get(admin, 1).nextDueAt()).isEqualTo(paris("2026-03-13T10:00"));
  }

  // Échange

  @Test
  void leDemandeurNeVoitNiNoteNiHistorique() {
    var admin = organisation("Alpha");
    var at = tickets.locate(ticket(admin, "Panne").token());
    tickets.take(admin, 1);
    tickets.note(admin, 1, "Client difficile");
    reply(admin, 1, Status.WAITING);
    assertThat(tickets.publicThread(at)).extracting(Entry::kind).containsExactly(Kind.REQUEST, Kind.REPLY);
    assertThat(tickets.thread(admin, at.id())).extracting(Entry::kind).contains(Kind.NOTE, Kind.EVENT);
  }

  @Test
  void refuseUneReponseEcriteSansAvoirLuLaDerniere() {
    var admin = organisation("Alpha");
    var other = colleague(admin, "Alex");
    var created = ticket(admin, "Panne");
    long seen = last(admin, tickets.get(admin, 1));
    // Une note ou un changement d'état ne gênent pas ; un message public, si.
    tickets.note(other, 1, "Je regarde");
    tickets.reply(admin, 1, "Première", Status.OPEN, seen);
    assertThatThrownBy(() -> tickets.reply(other, 1, "En double", Status.OPEN, seen)).isInstanceOf(Tickets.Crossed.class);
    long after = last(admin, tickets.get(admin, 1));
    tickets.followUp(tickets.locate(created.token()), "Merci, c'est réglé");
    assertThatThrownBy(() -> tickets.reply(other, 1, "Trop tard", Status.OPEN, after)).isInstanceOf(Tickets.Crossed.class);
    assertThat(tickets.publicThread(tickets.locate(created.token()))).hasSize(3);
  }

  @Test
  void unSeulAgentPrendLaDemande() throws Exception {
    var admin = organisation("Alpha");
    var agents = IntStream.range(0, 8).mapToObj(i -> colleague(admin, "Agent " + i)).toList();
    ticket(admin, "Panne");
    var results = together(agents.stream().<Callable<Object>>map(a -> () -> {
      tickets.take(a, 1);
      return "pris";
    }).toList());
    assertThat(results.stream().filter("pris"::equals)).hasSize(1);
    var winner = tickets.get(admin, 1).assigneeName();
    assertThat(results.stream().filter(UserError.class::isInstance).map(e -> ((UserError) e).getMessage())).hasSize(7).containsOnly(winner + " a déjà pris cette demande.");
  }

  @Test
  void refuseUneModificationPerimee() throws Exception {
    var admin = organisation("Alpha");
    ticket(admin, "Panne");
    List<Callable<Object>> changes = IntStream.range(0, 6).<Callable<Object>>mapToObj(i -> () -> {
      tickets.update(admin, 1, 0, Status.OPEN, Priority.values()[i % 4], admin.id());
      return "ok";
    }).toList();
    assertThat(together(changes).stream().filter("ok"::equals)).hasSize(1);
  }

  @Test
  void unNouveauLienRemplaceLAncien() {
    var admin = organisation("Alpha");
    var old = ticket(admin, "Panne").token();
    var fresh = tickets.renewLink(admin, 1);
    assertThatThrownBy(() -> tickets.locate(old)).isInstanceOf(NotFound.class);
    assertThat(tickets.get(tickets.locate(fresh)).number()).isEqualTo(1);
    assertThatThrownBy(() -> tickets.locate("nimporte-quoi")).isInstanceOf(NotFound.class);
  }

  // Recherche

  private List<String> search(Agent agent, String text) {
    return tickets.list(agent, new Filter(null, "", text, 0)).tickets().stream().map(Ticket::subject).sorted().toList();
  }

  @Test
  void chercheSansAccentsParRacineEtDansLesMessages() {
    var admin = organisation("Alpha");
    ticket(admin, "Problème de réseau");
    ticket(admin, "Factures manquantes");
    tickets.note(admin, 2, "Voir le dossier Zéphyr");
    assertThat(search(admin, "reseau")).containsExactly("Problème de réseau");
    assertThat(search(admin, "FACTURE manquante")).containsExactly("Factures manquantes");
    assertThat(search(admin, "zephyr")).containsExactly("Factures manquantes");
    assertThat(search(admin, "nadia")).hasSize(2);
    assertThat(search(admin, "bonjour -facture")).containsExactly("Problème de réseau");
    assertThat(search(admin, "#2")).containsExactly("Factures manquantes");
    assertThat(search(admin, "introuvable")).isEmpty();
    // Aucune saisie ne doit provoquer d'erreur de syntaxe.
    for (var odd : List.of("'", "\"", "a & | !", "(((", ":*", "%", "\\", "or or", "99999999999")) search(admin, odd);
  }

  @Test
  void filtreTrieEtPagine() {
    var admin = organisation("Alpha");
    for (int i = 1; i <= 30; i++) ticket(admin, "T" + i);
    tickets.update(admin, 17, 0, Status.OPEN, Priority.URGENT, admin.id());
    reply(admin, 3, Status.SOLVED);
    var first = tickets.list(admin, new Filter(Status.OPEN, "", "", 0));
    assertThat(first.total()).isEqualTo(29);
    assertThat(first.tickets()).hasSize(25);
    assertThat(first.tickets().getFirst().number()).isEqualTo(17); // la plus pressée d'abord
    assertThat(tickets.list(admin, new Filter(Status.OPEN, "", "", 1)).tickets()).hasSize(4);
    assertThat(tickets.list(admin, new Filter(Status.OPEN, "", "", 99)).page()).isEqualTo(1);
    assertThat(tickets.list(admin, new Filter(null, Filter.MINE, "", 0)).tickets()).extracting(Ticket::number).containsExactlyInAnyOrder(17, 3);
    assertThat(tickets.list(admin, new Filter(Status.OPEN, Filter.NOBODY, "", 0)).total()).isEqualTo(28);
    assertThat(tickets.counts(admin)).isEqualTo(new Tickets.Counts(29, 28, 0));
  }

  // Équipe

  @Test
  void uneInvitationNeSertQuUneFois() throws Exception {
    var admin = organisation("Alpha");
    var token = organisations.invite(admin, false);
    var results = together(IntStream.range(0, 5).<Callable<Object>>mapToObj(i -> () -> organisations.join(token, "A", email(), PASSWORD)).toList());
    assertThat(results.stream().filter(Agent.class::isInstance)).hasSize(1);
    var expired = organisations.invite(admin, true);
    clock.advance(Duration.ofDays(7));
    assertThatThrownBy(() -> organisations.join(expired, "A", email(), PASSWORD)).isInstanceOf(NotFound.class);
  }

  @Test
  void uneInvitationSurvitAUneAdresseDejaPrise() {
    var admin = organisation("Alpha");
    var token = organisations.invite(admin, false);
    assertThatThrownBy(() -> organisations.join(token, "A", admin.email().toUpperCase(), PASSWORD)).isInstanceOf(UserError.class);
    assertThat(organisations.join(token, "A", email(), PASSWORD).orgId()).isEqualTo(admin.orgId());
  }

  @Test
  void desactiverLibereLesDemandes() {
    var admin = organisation("Alpha");
    var alex = colleague(admin, "Alex");
    ticket(admin, "Panne");
    tickets.take(alex, 1);
    organisations.setActive(admin, alex.id(), false);
    assertThat(tickets.get(admin, 1).assigneeId()).isNull();
    assertThatThrownBy(() -> tickets.update(admin, 1, 2, Status.OPEN, Priority.NORMAL, alex.id())).hasMessageContaining("plus disponible");
    assertThatThrownBy(() -> organisations.setActive(admin, admin.id(), false)).isInstanceOf(UserError.class);
  }
}
