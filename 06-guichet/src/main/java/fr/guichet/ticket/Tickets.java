package fr.guichet.ticket;

import fr.guichet.NotFound;
import fr.guichet.Tenancy;
import fr.guichet.Tokens;
import fr.guichet.UserError;
import fr.guichet.org.Agent;
import fr.guichet.org.Organisations;
import fr.guichet.org.Organisations.Settings;
import fr.guichet.ticket.Entry.Kind;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Demandes et leurs délais. Chaque modification verrouille la demande, puis laisse une trace dans son fil. */
@Service
public class Tickets {
  static final int PAGE_SIZE = 25;

  public record Created(long orgId, long id, int number, String token) {}

  public record Page(List<Ticket> tickets, int page, int pages, int total) {}

  public record Filter(Status status, String assignee, String search, int page) {
    public static final String MINE = "moi";
    public static final String NOBODY = "personne";
  }

  public record Counts(int open, int unassigned, int late) {}

  /** Une nouvelle réponse est arrivée pendant la rédaction : à relire avant d'envoyer. */
  public static class Crossed extends RuntimeException {}

  private static final String COLUMNS = """
      t.id, t.number, t.requester_name, t.requester_email, t.subject, t.status, t.priority, t.assignee_id, a.name AS assignee_name,
      t.version, t.created_at, t.updated_at, t.response_due_at, t.responded_at, t.used_seconds, t.running_since, t.resolution_due_at""";
  private static final String FROM = " FROM ticket t LEFT JOIN agent a ON a.id = t.assignee_id ";
  /** Même règle que Ticket.nextDueAt ; LEAST ignore les valeurs nulles. */
  private static final String NEXT_DUE = "LEAST(CASE WHEN t.responded_at IS NULL AND t.status = 'OPEN' THEN t.response_due_at END, t.resolution_due_at)";

  private final JdbcClient db;
  private final Tenancy tenancy;
  private final Organisations organisations;
  private final Clock clock;

  Tickets(JdbcClient db, Tenancy tenancy, Organisations organisations, Clock clock) {
    this.db = db;
    this.tenancy = tenancy;
    this.organisations = organisations;
    this.clock = clock;
  }

  /** PostgreSQL garde les microsecondes : on tronque pour que relire donne exactement ce qu'on a écrit. */
  private Instant now() {
    return clock.instant().truncatedTo(ChronoUnit.MICROS);
  }

  private static Timestamp sql(Instant at) {
    return at == null ? null : Timestamp.from(at);
  }

  // Côté demandeur

  public Created create(long orgId, String name, String email, String subject, String body) {
    var now = now();
    var token = Tokens.create();
    var settings = organisations.settings(orgId);
    var target = settings.targets().get(Priority.NORMAL);
    var calendar = settings.calendar();
    return tenancy.in(orgId, () -> {
      // Verrouille la ligne de l'organisation : numéros consécutifs, sans doublon ni trou.
      int number = db.sql("UPDATE organisation SET next_ticket = next_ticket + 1 RETURNING next_ticket - 1").query(Integer.class).single();
      long id = db.sql("""
          INSERT INTO ticket (org_id, number, token_hash, requester_name, requester_email, subject, status, priority, created_at, updated_at,
                              response_due_at, running_since, resolution_due_at)
          VALUES (?, ?, ?, ?, ?, ?, 'OPEN', 'NORMAL', ?, ?, ?, ?, ?) RETURNING id""")
          .params(orgId, number, Tokens.hash(token), name, email, subject, sql(now), sql(now),
              sql(calendar.plus(now, Duration.ofMinutes(target.responseMinutes()))), sql(now), sql(calendar.plus(now, Duration.ofMinutes(target.resolutionMinutes()))))
          .query(Long.class).single();
      append(orgId, id, Kind.REQUEST, name, body, now);
      return new Created(orgId, id, number, token);
    });
  }

  /** Demande et organisation désignées par un lien de suivi. */
  public record Located(long orgId, long id) {}

  public Located locate(String token) {
    return db.sql("SELECT org_id, id FROM find_ticket(?)").param(Tokens.hash(token))
        .query((r, i) -> new Located(r.getLong(1), r.getLong(2))).optional().orElseThrow(NotFound::new);
  }

  public Ticket get(Located at) {
    return tenancy.in(at.orgId(), () -> read("WHERE t.id = ?", at.id()));
  }

  /** Fil visible du demandeur : ni notes internes, ni historique. */
  public List<Entry> publicThread(Located at) {
    return thread(at.orgId(), at.id(), "AND kind IN ('REQUEST', 'REPLY')");
  }

  /** Message du demandeur. La demande redevient à traiter et son délai reprend. */
  public void followUp(Located at, String body) {
    var settings = organisations.settings(at.orgId());
    tenancy.run(at.orgId(), () -> {
      var ticket = lock("t.id = ?", at.id());
      append(at.orgId(), ticket.id(), Kind.REQUEST, ticket.requesterName(), body, now());
      if (ticket.status() != Status.OPEN) {
        event(at.orgId(), ticket.id(), ticket.requesterName(), "a relancé la demande");
      }
      store(ticket, Status.OPEN, ticket.priority(), ticket.assigneeId(), ticket.respondedAt(), settings);
    });
  }

  // Côté équipe

  public Page list(Agent agent, Filter filter) {
    var where = new StringBuilder("WHERE true");
    var params = new ArrayList<Object>();
    if (filter.status() != null) {
      where.append(" AND t.status = ?");
      params.add(filter.status().name());
    }
    if (Filter.MINE.equals(filter.assignee())) {
      where.append(" AND t.assignee_id = ?");
      params.add(agent.id());
    } else if (Filter.NOBODY.equals(filter.assignee())) {
      where.append(" AND t.assignee_id IS NULL");
    }
    var search = filter.search() == null ? "" : filter.search().strip();
    if (search.matches("#?\\d{1,9}")) {
      where.append(" AND t.number = ?");
      params.add(Integer.parseInt(search.replace("#", "")));
    } else if (!search.isEmpty()) {
      // websearch_to_tsquery accepte n'importe quel texte sans erreur : guillemets, moins, ou.
      where.append(" AND t.id IN (SELECT search_tickets(?))");
      params.add(search);
    }
    var from = FROM + where;
    return tenancy.in(agent.orgId(), () -> {
      int total = db.sql("SELECT count(*)" + from).params(params).query(Integer.class).single();
      int pages = Math.max(1, (total + PAGE_SIZE - 1) / PAGE_SIZE);
      int page = Math.clamp(filter.page(), 0, pages - 1);
      var tickets = db.sql("SELECT " + COLUMNS + from + " ORDER BY " + NEXT_DUE + " NULLS LAST, t.updated_at DESC, t.id LIMIT " + PAGE_SIZE + " OFFSET " + page * PAGE_SIZE)
          .params(params).query(Tickets::map).list();
      return new Page(tickets, page, pages, total);
    });
  }

  public Counts counts(Agent agent) {
    return tenancy.in(agent.orgId(), () -> db.sql("SELECT count(*), count(*) FILTER (WHERE t.assignee_id IS NULL), count(*) FILTER (WHERE " + NEXT_DUE + " < ?) FROM ticket t WHERE t.status = 'OPEN'")
        .param(sql(now())).query((r, i) -> new Counts(r.getInt(1), r.getInt(2), r.getInt(3))).single());
  }

  public Ticket get(Agent agent, int number) {
    return tenancy.in(agent.orgId(), () -> read("WHERE t.number = ?", number));
  }

  public List<Entry> thread(Agent agent, long ticketId) {
    return thread(agent.orgId(), ticketId, "");
  }

  /**
   * Répond au demandeur, puis place la demande dans l'état voulu. lastSeen est le dernier élément affiché à
   * l'agent : si un message public plus récent existe, rien n'est envoyé et Crossed est levée.
   */
  public void reply(Agent agent, int number, String body, Status next, long lastSeen) {
    var settings = organisations.settings(agent.orgId());
    tenancy.run(agent.orgId(), () -> {
      var ticket = lock("t.number = ?", number);
      boolean crossed = db.sql("SELECT EXISTS (SELECT 1 FROM entry WHERE ticket_id = ? AND id > ? AND kind IN ('REQUEST', 'REPLY'))").params(ticket.id(), lastSeen).query(Boolean.class).single();
      if (crossed) throw new Crossed();
      var now = now();
      append(agent.orgId(), ticket.id(), Kind.REPLY, agent.displayName(), body, now);
      if (next != ticket.status()) event(agent.orgId(), ticket.id(), agent.displayName(), "a changé l'état : " + next.label());
      // Répondre à une demande libre, c'est la prendre en charge.
      var assignee = ticket.assigneeId() == null ? Long.valueOf(agent.id()) : ticket.assigneeId();
      store(ticket, next, ticket.priority(), assignee, ticket.respondedAt() == null ? now : ticket.respondedAt(), settings);
    });
  }

  public void note(Agent agent, int number, String body) {
    tenancy.run(agent.orgId(), () -> append(agent.orgId(), lock("t.number = ?", number).id(), Kind.NOTE, agent.displayName(), body, now()));
  }

  /** Prend une demande libre. Si deux agents cliquent en même temps, le second apprend qui l'a prise. */
  public void take(Agent agent, int number) {
    var settings = organisations.settings(agent.orgId());
    tenancy.run(agent.orgId(), () -> {
      var ticket = lock("t.number = ?", number);
      if (Objects.equals(ticket.assigneeId(), agent.id())) return;
      if (ticket.assigneeId() != null) throw new UserError(ticket.assigneeName() + " a déjà pris cette demande.");
      event(agent.orgId(), ticket.id(), agent.displayName(), "a pris la demande");
      store(ticket, ticket.status(), ticket.priority(), agent.id(), ticket.respondedAt(), settings);
    });
  }

  public void update(Agent agent, int number, int version, Status status, Priority priority, Long assigneeId) {
    var settings = organisations.settings(agent.orgId());
    tenancy.run(agent.orgId(), () -> {
      var ticket = lock("t.number = ?", number);
      if (ticket.version() != version) throw new UserError("Cette demande a changé entre-temps. Vérifiez son état avant de recommencer.");
      var who = agent.displayName();
      if (status != ticket.status()) event(agent.orgId(), ticket.id(), who, "a changé l'état : " + status.label());
      if (priority != ticket.priority()) event(agent.orgId(), ticket.id(), who, "a changé la priorité : " + priority.label());
      if (!Objects.equals(assigneeId, ticket.assigneeId())) {
        var name = assigneeId == null ? "personne" : db.sql("SELECT name FROM agent WHERE id = ? AND active").param(assigneeId).query(String.class).optional()
            .orElseThrow(() -> new UserError("Ce membre de l'équipe n'est plus disponible."));
        event(agent.orgId(), ticket.id(), who, "a confié la demande à " + name);
      }
      store(ticket, status, priority, assigneeId, ticket.respondedAt(), settings);
    });
  }

  /** Remplace le lien de suivi, si le demandeur a perdu le sien. L'ancien cesse de fonctionner. */
  public String renewLink(Agent agent, int number) {
    var token = Tokens.create();
    tenancy.run(agent.orgId(), () -> {
      var ticket = lock("t.number = ?", number);
      db.sql("UPDATE ticket SET token_hash = ? WHERE id = ?").params(Tokens.hash(token), ticket.id()).update();
      event(agent.orgId(), ticket.id(), agent.displayName(), "a créé un nouveau lien de suivi");
    });
    return token;
  }

  // Délais et écriture

  /**
   * Enregistre l'état voulu et recalcule les échéances. Le temps ouvré déjà consommé est conservé à travers les
   * pauses et les changements de priorité.
   */
  private void store(Ticket t, Status status, Priority priority, Long assigneeId, Instant respondedAt, Settings settings) {
    var now = now();
    var calendar = settings.calendar();
    var target = settings.targets().get(priority);
    long used = t.usedSeconds();
    var since = t.runningSince();
    var due = t.resolutionDueAt();
    var responseDue = t.responseDueAt();
    boolean runs = status == Status.OPEN;
    if (since != null && !runs) {
      used += calendar.between(since, now).toSeconds();
      since = null;
      due = null;
    } else if (runs && (since == null || priority != t.priority())) {
      if (since == null) since = now;
      due = calendar.plus(since, Duration.ofMinutes(target.resolutionMinutes()).minusSeconds(used));
    }
    if (priority != t.priority() && respondedAt == null) responseDue = calendar.plus(t.createdAt(), Duration.ofMinutes(target.responseMinutes()));
    db.sql("""
        UPDATE ticket SET status = ?, priority = ?, assignee_id = ?, responded_at = ?, response_due_at = ?, used_seconds = ?, running_since = ?,
               resolution_due_at = ?, updated_at = ?, version = version + 1 WHERE id = ?""")
        .params(status.name(), priority.name(), assigneeId, sql(respondedAt), sql(responseDue), used, sql(since), sql(due), sql(now), t.id()).update();
  }

  private void append(long orgId, long ticketId, Kind kind, String author, String body, Instant at) {
    db.sql("INSERT INTO entry (org_id, ticket_id, kind, author, body, created_at) VALUES (?, ?, ?, ?, ?, ?)").params(orgId, ticketId, kind.name(), author, body, sql(at)).update();
  }

  private void event(long orgId, long ticketId, String author, String what) {
    append(orgId, ticketId, Kind.EVENT, author, what, now());
  }

  private List<Entry> thread(long orgId, long ticketId, String restriction) {
    return tenancy.in(orgId, () -> db.sql("SELECT id, kind, author, body, created_at FROM entry WHERE ticket_id = ? " + restriction + " ORDER BY id").param(ticketId)
        .query((r, i) -> new Entry(r.getLong(1), Kind.valueOf(r.getString(2)), r.getString(3), r.getString(4), r.getTimestamp(5).toInstant())).list());
  }

  private Ticket read(String where, Object param) {
    return db.sql("SELECT " + COLUMNS + FROM + where).param(param).query(Tickets::map).optional().orElseThrow(NotFound::new);
  }

  /** Verrouille d'abord, lit ensuite : après une attente, une lecture en une seule requête garderait l'ancien responsable. */
  private Ticket lock(String condition, Object param) {
    long id = db.sql("SELECT t.id FROM ticket t WHERE " + condition + " FOR UPDATE").param(param).query(Long.class).optional().orElseThrow(NotFound::new);
    return read("WHERE t.id = ?", id);
  }

  private static Ticket map(ResultSet r, int row) throws SQLException {
    return new Ticket(r.getLong("id"), r.getInt("number"), r.getString("requester_name"), r.getString("requester_email"), r.getString("subject"),
        Status.valueOf(r.getString("status")), Priority.valueOf(r.getString("priority")), r.getObject("assignee_id", Long.class), r.getString("assignee_name"),
        r.getInt("version"), instant(r, "created_at"), instant(r, "updated_at"), instant(r, "response_due_at"), instant(r, "responded_at"),
        r.getLong("used_seconds"), instant(r, "running_since"), instant(r, "resolution_due_at"));
  }

  private static Instant instant(ResultSet r, String column) throws SQLException {
    return Optional.ofNullable(r.getTimestamp(column)).map(Timestamp::toInstant).orElse(null);
  }
}
