package fr.guichet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import fr.guichet.org.Agent;
import fr.guichet.ticket.Priority;
import fr.guichet.ticket.Status;
import fr.guichet.ticket.Tickets.Filter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;

/** L'isolation doit tenir dans la base elle-même, y compris face à des requêtes qui oublient de filtrer. */
class IsolationTest extends IntegrationTest {
  private static final List<String> TABLES = List.of("organisation", "opening", "holiday", "target", "agent", "invitation", "ticket", "entry");

  @Test
  void sansOrganisationAnnonceeRienNEstVisible() {
    ticket(organisation("Alpha"), "Secret");
    for (var table : TABLES) assertThat(db.sql("SELECT count(*) FROM " + table).query(Integer.class).single()).as(table).isZero();
  }

  @Test
  void uneRequeteSansFiltreNeVoitEtNeToucheQueSonOrganisation() {
    var alpha = organisation("Alpha");
    var beta = organisation("Beta");
    ticket(alpha, "Pour Alpha");
    ticket(beta, "Pour Beta");
    tenancy.run(alpha.orgId(), () -> {
      assertThat(db.sql("SELECT subject FROM ticket").query(String.class).list()).containsExactly("Pour Alpha");
      assertThat(db.sql("UPDATE ticket SET subject = 'Modifié'").update()).isEqualTo(1);
    });
    assertThat(tickets.get(beta, 1).subject()).isEqualTo("Pour Beta");
    // La recherche contourne la politique d'isolation : elle doit filtrer d'elle-même.
    assertThat(tenancy.in(beta.orgId(), () -> db.sql("SELECT search_tickets('bonjour')").query(Long.class).list())).containsExactly(tickets.get(beta, 1).id());
    assertThat(db.sql("SELECT search_tickets('bonjour')").query(Long.class).list()).isEmpty();
  }

  @Test
  void impossibleDEcrireChezUnAutre() {
    var alpha = organisation("Alpha");
    var beta = organisation("Beta");
    ticket(alpha, "A");
    assertThatThrownBy(() -> tenancy.run(alpha.orgId(), () -> db.sql("INSERT INTO holiday VALUES (?, '2026-01-01')").param(beta.orgId()).update()))
        .isInstanceOf(DataAccessException.class).hasMessageContaining("row-level security");
    assertThatThrownBy(() -> tenancy.run(alpha.orgId(), () -> db.sql("UPDATE ticket SET org_id = ?").param(beta.orgId()).update())).isInstanceOf(DataAccessException.class);
    // Confier à l'agent d'une autre organisation : refusé par la clé étrangère composée.
    assertThatThrownBy(() -> tenancy.run(alpha.orgId(), () -> db.sql("UPDATE ticket SET assignee_id = ?").param(beta.id()).update())).isInstanceOf(DataAccessException.class);
    assertThatThrownBy(() -> tickets.update(alpha, 1, 0, Status.OPEN, Priority.LOW, beta.id())).isInstanceOf(UserError.class);
  }

  /** Une table ajoutée plus tard sans isolation ferait échouer ce test. */
  @Test
  void touteTableDOrganisationEstProtegee() {
    var unprotected = db.sql("""
        SELECT c.relname FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
        WHERE n.nspname = 'public' AND c.relkind = 'r' AND NOT c.relrowsecurity
          AND c.relname NOT LIKE 'spring_session%' AND c.relname <> 'flyway_schema_history'""").query(String.class).list();
    assertThat(unprotected).isEmpty();
    assertThat(db.sql("SELECT current_user").query(String.class).single()).isEqualTo("guichet_app");
    assertThat(db.sql("SELECT rolsuper OR rolbypassrls FROM pg_roles WHERE rolname = current_user").query(Boolean.class).single()).isFalse();
  }

  /** Les connexions sont réutilisées d'une organisation à l'autre : l'annonce ne doit jamais déborder. */
  @Test
  void neMelangeRienSousChargeSimultanee() throws Exception {
    var agents = new ArrayList<Agent>();
    for (int i = 0; i < 12; i++) agents.add(organisation("Org" + i));
    var work = new ArrayList<Callable<Object>>();
    for (var agent : agents) {
      for (int i = 0; i < 10; i++) work.add(() -> ticket(agent, agent.displayName()));
      for (int i = 0; i < 10; i++) {
        work.add(() -> tickets.list(agent, new Filter(null, "", "", 0)).tickets().stream().allMatch(t -> t.subject().equals(agent.displayName())));
      }
    }
    assertThat(together(work)).noneMatch(r -> r instanceof Exception || Boolean.FALSE.equals(r));
    for (var agent : agents) {
      var numbers = tickets.list(agent, new Filter(null, "", "", 0)).tickets().stream().map(t -> t.number()).sorted().toList();
      assertThat(numbers).containsExactly(1, 2, 3, 4, 5, 6, 7, 8, 9, 10);
    }
    assertThat(db.sql("SELECT count(*) FROM ticket").query(Integer.class).single()).isZero();
  }
}
