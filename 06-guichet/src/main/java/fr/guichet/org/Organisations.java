package fr.guichet.org;

import fr.guichet.NotFound;
import fr.guichet.Tenancy;
import fr.guichet.Tokens;
import fr.guichet.UserError;
import fr.guichet.sla.BusinessCalendar;
import fr.guichet.sla.BusinessCalendar.Hours;
import fr.guichet.ticket.Priority;
import java.sql.Timestamp;
import java.text.Normalizer;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.SortedSet;
import java.util.TreeSet;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.stereotype.Service;

/** Organisations, équipes et réglages. */
@Service
public class Organisations {
  private static final Duration INVITATION = Duration.ofDays(7);

  public record Organisation(long id, String name, String slug, ZoneId zone) {}

  public record Member(long id, String name, String email, boolean admin, boolean active) {}

  public record Target(int responseMinutes, int resolutionMinutes) {}

  public record Settings(ZoneId zone, Map<DayOfWeek, Hours> week, SortedSet<LocalDate> holidays, Map<Priority, Target> targets) {
    public BusinessCalendar calendar() {
      return new BusinessCalendar(zone, week, holidays);
    }
  }

  private final JdbcClient db;
  private final Tenancy tenancy;
  private final PasswordEncoder passwords;
  private final FindByIndexNameSessionRepository<? extends Session> sessions;
  private final Clock clock;

  Organisations(JdbcClient db, Tenancy tenancy, PasswordEncoder passwords, FindByIndexNameSessionRepository<? extends Session> sessions, Clock clock) {
    this.db = db;
    this.tenancy = tenancy;
    this.passwords = passwords;
    this.sessions = sessions;
    this.clock = clock;
  }

  /** Crée l'organisation avec des réglages usuels et son premier administrateur. */
  public Agent register(String name, String zone, String agentName, String email, String password) {
    var hash = passwords.encode(password); // hors transaction : le calcul est long
    long id = db.sql("SELECT nextval('organisation_id')").query(Long.class).single();
    return tenancy.in(id, () -> {
      db.sql("INSERT INTO organisation (id, name, slug, zone) VALUES (?, ?, ?, ?)").params(id, name, slug(name, id), zone).update();
      for (int day = 1; day <= 5; day++) {
        db.sql("INSERT INTO opening VALUES (?, ?, ?, ?)").params(id, day, 9 * 60, 18 * 60).update();
      }
      var targets = Map.of(Priority.URGENT, new Target(60, 240), Priority.HIGH, new Target(120, 540), Priority.NORMAL, new Target(240, 1620), Priority.LOW, new Target(540, 2700));
      targets.forEach((priority, t) -> db.sql("INSERT INTO target VALUES (?, ?, ?, ?)").params(id, priority.name(), t.responseMinutes(), t.resolutionMinutes()).update());
      return insertAgent(id, agentName, email, hash, true);
    });
  }

  /** « Atelier Vélo » devient « atelier-velo-12 » : lisible, et unique grâce au numéro. */
  private static String slug(String name, long id) {
    var plain = Normalizer.normalize(name, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-");
    return (plain.substring(0, Math.min(40, plain.length())) + "-" + id).replaceAll("-+", "-").replaceAll("^-", "");
  }

  private Agent insertAgent(long orgId, String name, String email, String hash, boolean admin) {
    try {
      long id = db.sql("INSERT INTO agent (org_id, email, name, password_hash, admin) VALUES (?, ?, ?, ?, ?) RETURNING id").params(orgId, email, name, hash, admin).query(Long.class).single();
      return new Agent(id, orgId, email, name, admin);
    } catch (DuplicateKeyException e) {
      throw new UserError("Un compte existe déjà avec cette adresse.");
    }
  }

  public long idOf(String slug) {
    // La fonction renvoie NULL, et non aucune ligne, quand rien ne correspond.
    return db.sql("SELECT id FROM find_organisation(?) AS id WHERE id IS NOT NULL").param(slug).query(Long.class).optional().orElseThrow(NotFound::new);
  }

  public Organisation get(long orgId) {
    return tenancy.in(orgId, () -> db.sql("SELECT id, name, slug, zone FROM organisation")
        .query((r, i) -> new Organisation(r.getLong(1), r.getString(2), r.getString(3), ZoneId.of(r.getString(4)))).single());
  }

  // Équipe

  public List<Member> members(long orgId) {
    return tenancy.in(orgId, () -> db.sql("SELECT id, name, email, admin, active FROM agent ORDER BY active DESC, lower(name), id")
        .query((r, i) -> new Member(r.getLong(1), r.getString(2), r.getString(3), r.getBoolean(4), r.getBoolean(5))).list());
  }

  /** Crée une invitation et renvoie son jeton, qui ne sera plus jamais affiché. */
  public String invite(Agent by, boolean admin) {
    var token = Tokens.create();
    tenancy.run(by.orgId(), () -> {
      db.sql("DELETE FROM invitation WHERE expires_at <= ?").param(Timestamp.from(clock.instant())).update();
      db.sql("INSERT INTO invitation VALUES (?, ?, ?, ?)").params(Tokens.hash(token), by.orgId(), admin, Timestamp.from(clock.instant().plus(INVITATION))).update();
    });
    return token;
  }

  /** Nom de l'organisation qui invite, ou NotFound si le lien n'est plus valable. */
  public String invitedTo(String token) {
    long orgId = orgOfInvitation(token);
    return tenancy.in(orgId, () -> db.sql("SELECT o.name FROM organisation o, invitation i WHERE i.token_hash = ? AND i.expires_at > ?")
        .params(Tokens.hash(token), Timestamp.from(clock.instant())).query(String.class).optional()).orElseThrow(NotFound::new);
  }

  public Agent join(String token, String name, String email, String password) {
    long orgId = orgOfInvitation(token);
    var hash = passwords.encode(password);
    return tenancy.in(orgId, () -> {
      // Supprimer et lire en une instruction : une invitation ne sert qu'une fois, même ouverte deux fois.
      var admin = db.sql("DELETE FROM invitation WHERE token_hash = ? AND expires_at > ? RETURNING admin")
          .params(Tokens.hash(token), Timestamp.from(clock.instant())).query(Boolean.class).optional().orElseThrow(NotFound::new);
      return insertAgent(orgId, name, email, hash, admin);
    });
  }

  private long orgOfInvitation(String token) {
    return db.sql("SELECT org FROM find_invitation(?) AS org WHERE org IS NOT NULL").param(Tokens.hash(token)).query(Long.class).optional().orElseThrow(NotFound::new);
  }

  /** Active ou désactive un membre. Désactivé, il est déconnecté partout et ses demandes redeviennent libres. */
  public void setActive(Agent by, long memberId, boolean active) {
    if (memberId == by.id()) throw new UserError("Vous ne pouvez pas désactiver votre propre compte.");
    tenancy.run(by.orgId(), () -> {
      if (db.sql("UPDATE agent SET active = ? WHERE id = ?").params(active, memberId).update() == 0) throw new NotFound();
      if (!active) db.sql("UPDATE ticket SET assignee_id = NULL, version = version + 1 WHERE assignee_id = ? AND status <> 'SOLVED'").param(memberId).update();
    });
    if (!active) sessions.findByPrincipalName(Long.toString(memberId)).keySet().forEach(sessions::deleteById);
  }

  // Réglages

  public Settings settings(long orgId) {
    return tenancy.in(orgId, () -> {
      var week = new EnumMap<DayOfWeek, Hours>(DayOfWeek.class);
      db.sql("SELECT day, opens, closes FROM opening").query(r -> {
        week.put(DayOfWeek.of(r.getInt(1)), new Hours(r.getInt(2), r.getInt(3)));
      });
      var targets = new EnumMap<Priority, Target>(Priority.class);
      db.sql("SELECT priority, response_minutes, resolution_minutes FROM target").query(r -> {
        targets.put(Priority.valueOf(r.getString(1)), new Target(r.getInt(2), r.getInt(3)));
      });
      var zone = db.sql("SELECT zone FROM organisation").query(String.class).single();
      var holidays = new TreeSet<>(db.sql("SELECT day FROM holiday").query(LocalDate.class).list());
      return new Settings(ZoneId.of(zone), week, holidays, targets);
    });
  }

  /** Les délais des demandes en cours ne sont pas recalculés : l'engagement pris ne change pas après coup. */
  public void save(Agent by, Settings settings) {
    settings.calendar(); // refuse un calendrier sans aucune ouverture
    long id = by.orgId();
    tenancy.run(id, () -> {
      db.sql("UPDATE organisation SET zone = ?").param(settings.zone().getId()).update();
      db.sql("DELETE FROM opening").update();
      settings.week().forEach((day, h) -> db.sql("INSERT INTO opening VALUES (?, ?, ?, ?)").params(id, day.getValue(), h.opens(), h.closes()).update());
      db.sql("DELETE FROM holiday").update();
      settings.holidays().forEach(day -> db.sql("INSERT INTO holiday VALUES (?, ?)").params(id, day).update());
      settings.targets().forEach((p, t) -> db.sql("UPDATE target SET response_minutes = ?, resolution_minutes = ? WHERE priority = ?")
          .params(t.responseMinutes(), t.resolutionMinutes(), p.name()).update());
    });
  }
}
