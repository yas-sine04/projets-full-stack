package fr.enclume.ticket;

import fr.enclume.ApiException;
import fr.enclume.account.Account;
import fr.enclume.account.Accounts;
import fr.enclume.account.Viewer;
import fr.enclume.live.Live;
import fr.enclume.repo.Repo;
import fr.enclume.repo.Role;
import fr.enclume.text.Markdown;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Tickets et tout ce que les demandes de fusion ont en commun avec eux : fil, étiquettes, personnes, notifications. */
@Service
public class Tickets {
  static final int MAX_BODY = 50_000;
  private static final int PAGE = 25;

  public record Label(long id, String name, int tone) {}

  public record Row(int number, boolean pull, String title, String state, String author, OffsetDateTime createdAt, int comments, List<Long> labels, String ci) {}

  public record Page(List<Row> items, boolean more, int open, int closed) {}

  public record Entry(long id, String kind, String author, String body, String html, String sha, OffsetDateTime createdAt, OffsetDateTime editedAt) {}

  public record View(int number, boolean pull, String title, String body, String html, String author, String state, OffsetDateTime createdAt, List<Long> labels, List<String> assignees, List<Entry> entries, boolean canEdit) {}

  /** Identité d'un ticket, une fois l'accès à son dépôt vérifié. */
  record Ref(long id, long repoId, int number, boolean isPull, String title, String body, long authorId, String author, String state, OffsetDateTime createdAt) {
    boolean isOpen() {
      return state.equals("OPEN");
    }
  }

  public record Notice(String owner, String repo, int number, boolean pull, String title, String summary, boolean unread, OffsetDateTime updatedAt) {}

  private record Counts(int open, int closed) {}

  private final JdbcClient db;
  private final Accounts accounts;
  private final Live live;

  Tickets(JdbcClient db, Accounts accounts, Live live) {
    this.db = db;
    this.accounts = accounts;
    this.live = live;
  }

  // Lecture

  Ref ref(Repo repo, int number) {
    return db.sql("SELECT t.id, t.repo_id, t.number, t.is_pull, t.title, t.body, t.author_id, a.username AS author, t.state, t.created_at FROM ticket t JOIN account a ON a.id = t.author_id WHERE t.repo_id = ? AND t.number = ?")
        .params(repo.id(), number).query(Ref.class).optional().orElseThrow(() -> ApiException.notFound("Le ticket #" + number + " n'existe pas."));
  }

  public Page list(Repo repo, boolean pulls, boolean open, Long label, String text, int page) {
    var where = """
         FROM ticket t WHERE t.repo_id = :repo AND t.is_pull = :pulls
         AND (:label::bigint IS NULL OR EXISTS (SELECT 1 FROM ticket_label l WHERE l.ticket_id = t.id AND l.label_id = :label::bigint))
         AND (:text = '' OR t.search @@ websearch_to_tsquery('french', :text) OR '#' || t.number = :text)
        """;
    var rows = db.sql("""
        SELECT t.*, (SELECT username FROM account WHERE id = t.author_id) AS author,
          (SELECT count(*) FROM entry e WHERE e.ticket_id = t.id AND e.kind = 'COMMENT') AS comments,
          ARRAY(SELECT label_id FROM ticket_label l WHERE l.ticket_id = t.id ORDER BY 1) AS labels,
          (SELECT p.status FROM pull JOIN pipeline p ON p.sha = pull.head_sha AND p.repo_id = t.repo_id WHERE pull.ticket_id = t.id ORDER BY p.id DESC LIMIT 1) AS ci
        """ + where + "AND (t.state = 'OPEN') = :open ORDER BY t.number DESC LIMIT " + (PAGE + 1) + " OFFSET :skip")
        .param("repo", repo.id()).param("pulls", pulls).param("open", open).param("label", label).param("text", text.strip()).param("skip", (page - 1) * PAGE).query(Tickets::row).list();
    var counts = db.sql("SELECT count(*) FILTER (WHERE t.state = 'OPEN') AS open, count(*) FILTER (WHERE t.state <> 'OPEN') AS closed" + where)
        .param("repo", repo.id()).param("pulls", pulls).param("label", label).param("text", text.strip()).query(Counts.class).single();
    return new Page(rows.subList(0, Math.min(PAGE, rows.size())), rows.size() > PAGE, counts.open(), counts.closed());
  }

  private static Row row(ResultSet r, int n) throws SQLException {
    return new Row(r.getInt("number"), r.getBoolean("is_pull"), r.getString("title"), r.getString("state"), r.getString("author"), r.getObject("created_at", OffsetDateTime.class),
        r.getInt("comments"), List.of((Long[]) r.getArray("labels").getArray()), r.getString("ci"));
  }

  public View view(Viewer viewer, Repo repo, int number) {
    var t = ref(repo, number);
    var labels = db.sql("SELECT label_id FROM ticket_label WHERE ticket_id = ? ORDER BY 1").param(t.id()).query(Long.class).list();
    var assignees = db.sql("SELECT a.username FROM assignee x JOIN account a ON a.id = x.account_id WHERE x.ticket_id = ? ORDER BY 1").param(t.id()).query(String.class).list();
    var context = context(repo);
    var entries = db.sql("SELECT e.*, a.username AS author FROM entry e LEFT JOIN account a ON a.id = e.author_id WHERE e.ticket_id = ? ORDER BY e.id").param(t.id())
        .query((r, n) -> new Entry(r.getLong("id"), r.getString("kind"), r.getString("author"), r.getString("body"), Markdown.html(r.getString("body"), context), r.getString("sha"),
            r.getObject("created_at", OffsetDateTime.class), r.getObject("edited_at", OffsetDateTime.class))).list();
    if (viewer.account() != null) db.sql("UPDATE notification SET unread = false WHERE account_id = ? AND ticket_id = ? AND unread").params(viewer.id(), t.id()).update();
    return new View(t.number(), t.isPull(), t.title(), t.body(), Markdown.html(t.body(), context), t.author(), t.state(), t.createdAt(), labels, assignees, entries, canEdit(viewer, repo, t));
  }

  static Markdown.Context context(Repo repo) {
    return new Markdown.Context(repo.fullName(), null, null);
  }

  private static boolean canEdit(Viewer viewer, Repo repo, Ref t) {
    return viewer.account() != null && (t.authorId() == viewer.id() || repo.allows(Role.WRITE));
  }

  // Écriture

  static String title(String title) {
    if (title == null || title.isBlank()) throw ApiException.invalid("Donnez un titre.");
    if (title.length() > 200) throw ApiException.invalid("Le titre contient au plus 200 caractères.");
    return title.strip().replaceAll("\\p{Cntrl}+", " ");
  }

  static String body(String body) {
    if (body == null) return "";
    if (body.length() > MAX_BODY) throw ApiException.invalid("Le texte contient au plus 50 000 caractères.");
    return body.replace("\0", "").strip();
  }

  /** Numéros sans trou ni doublon : le verrou sur la ligne du dépôt départage deux créations simultanées. */
  @Transactional
  public Ref insert(Repo repo, Account author, boolean pull, String title, String body) {
    int number = db.sql("UPDATE repository SET last_number = last_number + 1 WHERE id = ? RETURNING last_number").param(repo.id()).query(Integer.class).single();
    db.sql("INSERT INTO ticket (repo_id, number, is_pull, title, body, author_id) VALUES (?, ?, ?, ?, ?, ?)").params(repo.id(), number, pull, title(title), body(body), author.id()).update();
    var created = ref(repo, number);
    notify(repo, created, author.id(), (pull ? "Demande de fusion ouverte par " : "Ticket ouvert par ") + author.username(), created.body());
    live.publish(repo.id(), "tickets");
    return created;
  }

  @Transactional
  public int create(Repo repo, Viewer viewer, String title, String body) {
    return insert(repo, viewer.require(), false, title, body).number();
  }

  public void edit(Repo repo, Viewer viewer, int number, String title, String body) {
    var t = editable(repo, viewer, number);
    db.sql("UPDATE ticket SET title = ?, body = ?, updated_at = now() WHERE id = ?").params(title == null ? t.title() : title(title), body == null ? t.body() : body(body), t.id()).update();
    changed(t);
  }

  private Ref editable(Repo repo, Viewer viewer, int number) {
    viewer.require();
    var t = ref(repo, number);
    if (!canEdit(viewer, repo, t)) throw ApiException.forbidden("Seules la personne qui l'a ouvert et l'équipe du dépôt peuvent modifier ce ticket.");
    return t;
  }

  @Transactional
  public void comment(Repo repo, Viewer viewer, int number, String body) {
    var author = viewer.require();
    var t = ref(repo, number);
    if (body(body).isEmpty()) throw ApiException.invalid("Écrivez un commentaire.");
    add(t, author.id(), "COMMENT", body(body), null);
    notify(repo, t, author.id(), author.username() + " a commenté", body);
  }

  public void editComment(Repo repo, Viewer viewer, int number, long id, String body) {
    viewer.require();
    if (body(body).isEmpty()) throw ApiException.invalid("Écrivez un commentaire.");
    var t = ref(repo, number);
    if (db.sql("UPDATE entry SET body = ?, edited_at = now() WHERE id = ? AND ticket_id = ? AND author_id = ? AND kind = 'COMMENT'").params(body(body), id, t.id(), viewer.id()).update() == 0) {
      throw ApiException.forbidden("Seule la personne qui l'a écrit peut modifier un commentaire.");
    }
    changed(t);
  }

  void add(Ref t, Long authorId, String kind, String body, String sha) {
    db.sql("INSERT INTO entry (ticket_id, author_id, kind, body, sha) VALUES (?, ?, ?, ?, ?)").params(t.id(), authorId, kind, body, sha).update();
    changed(t);
  }

  void changed(Ref t) {
    db.sql("UPDATE ticket SET updated_at = now() WHERE id = ?").param(t.id()).update();
    live.publish(t.repoId(), "tickets");
    live.publish(t.repoId(), "ticket:" + t.number());
  }

  /** Ferme ou rouvre. Renvoie false si c'était déjà fait. */
  @Transactional
  public boolean setOpen(Repo repo, Viewer viewer, int number, boolean open) {
    var t = editable(repo, viewer, number);
    if (t.state().equals("MERGED")) throw ApiException.conflict("Cette demande est déjà fusionnée.");
    return setOpen(repo, t, viewer.account(), open, "");
  }

  boolean setOpen(Repo repo, Ref t, Account actor, boolean open, String reason) {
    if (db.sql("UPDATE ticket SET state = ? WHERE id = ? AND state = ?").params(open ? "OPEN" : "CLOSED", t.id(), open ? "CLOSED" : "OPEN").update() == 0) return false;
    add(t, actor == null ? null : actor.id(), open ? "REOPEN" : "CLOSE", reason, null);
    notify(repo, t, actor == null ? 0 : actor.id(), (open ? "Rouvert" : "Fermé") + (actor == null ? "" : " par " + actor.username()), "");
    return true;
  }

  /** Ferme les tickets qu'un texte dit corriger, par exemple « corrige #12 ». */
  @Transactional
  public void closeMentioned(Repo repo, Account actor, String text, String source) {
    for (var found : java.util.regex.Pattern.compile("(?iu)(?<!\\p{L})(?:ferme|corrige|closes|fixes)\\s+#(\\d{1,9})\\b").matcher(text).results().toList()) {
      var number = Integer.parseInt(found.group(1));
      var exists = db.sql("SELECT count(*) FROM ticket WHERE repo_id = ? AND number = ? AND NOT is_pull").params(repo.id(), number).query(Integer.class).single() > 0;
      if (exists) setOpen(repo, ref(repo, number), actor, false, source);
    }
  }

  // Étiquettes et personnes

  public List<Label> labels(Repo repo) {
    return db.sql("SELECT id, name, tone FROM label WHERE repo_id = ? ORDER BY name").param(repo.id()).query(Label.class).list();
  }

  public void addLabel(Repo repo, String name, int tone) {
    if (name == null || name.isBlank() || name.length() > 40 || tone < 0 || tone > 6) throw ApiException.invalid("Nommez l'étiquette (40 caractères au plus) et choisissez une couleur.");
    try {
      db.sql("INSERT INTO label (repo_id, name, tone) VALUES (?, ?, ?)").params(repo.id(), name.strip(), tone).update();
    } catch (DuplicateKeyException e) {
      throw ApiException.conflict("Cette étiquette existe déjà.");
    }
  }

  public void removeLabel(Repo repo, long id) {
    db.sql("DELETE FROM label WHERE repo_id = ? AND id = ?").params(repo.id(), id).update();
  }

  @Transactional
  public void setLabels(Repo repo, int number, List<Long> ids) {
    var t = ref(repo, number);
    db.sql("DELETE FROM ticket_label WHERE ticket_id = ?").param(t.id()).update();
    for (long id : Set.copyOf(ids)) db.sql("INSERT INTO ticket_label SELECT ?, id FROM label WHERE id = ? AND repo_id = ?").params(t.id(), id, repo.id()).update();
    changed(t);
  }

  @Transactional
  public void setAssignees(Repo repo, Viewer viewer, int number, List<String> usernames) {
    var t = ref(repo, number);
    var before = db.sql("SELECT account_id FROM assignee WHERE ticket_id = ?").param(t.id()).query(Long.class).list();
    var chosen = new ArrayList<Account>();
    for (var username : Set.copyOf(usernames)) {
      var account = accounts.byUsername(username);
      if (!canRead(repo, account.id()) || !member(repo, account.id())) throw ApiException.invalid(username + " ne fait pas partie du dépôt.");
      chosen.add(account);
    }
    db.sql("DELETE FROM assignee WHERE ticket_id = ?").param(t.id()).update();
    for (var account : chosen) {
      db.sql("INSERT INTO assignee VALUES (?, ?)").params(t.id(), account.id()).update();
      if (!before.contains(account.id()) && account.id() != viewer.id()) send(account.id(), t, viewer.account().username() + " vous a confié ceci");
    }
    changed(t);
  }

  // Notifications

  /** Prévient les personnes qui ont participé, à qui c'est confié ou qui sont citées, si elles peuvent lire le dépôt. */
  void notify(Repo repo, Ref t, long actor, String summary, String text) {
    var people = new java.util.TreeSet<>(db.sql("""
        SELECT author_id FROM ticket WHERE id = :t UNION SELECT author_id FROM entry WHERE ticket_id = :t AND author_id IS NOT NULL
        UNION SELECT account_id FROM assignee WHERE ticket_id = :t
        UNION SELECT c.author_id FROM thread_comment c JOIN thread h ON h.id = c.thread_id WHERE h.ticket_id = :t""").param("t", t.id()).query(Long.class).list());
    for (var username : Markdown.mentions(text)) find(username).ifPresent(people::add);
    for (long person : people) if (person != actor && canRead(repo, person)) send(person, t, summary);
  }

  private Optional<Long> find(String username) {
    return db.sql("SELECT id FROM account WHERE username = ?").param(username).query(Long.class).optional();
  }

  private boolean member(Repo repo, long account) {
    return account == repo.ownerId() || db.sql("SELECT count(*) FROM member WHERE repo_id = ? AND account_id = ?").params(repo.id(), account).query(Integer.class).single() > 0;
  }

  private boolean canRead(Repo repo, long account) {
    return !repo.isPrivate() || member(repo, account);
  }

  private void send(long account, Ref t, String summary) {
    db.sql("INSERT INTO notification VALUES (?, ?, ?) ON CONFLICT (account_id, ticket_id) DO UPDATE SET summary = EXCLUDED.summary, unread = true, updated_at = now()").params(account, t.id(), summary).update();
  }

  public List<Notice> notifications(Account account) {
    return db.sql("""
        SELECT o.username AS owner, r.name AS repo, t.number, t.is_pull AS pull, t.title, n.summary, n.unread, n.updated_at
        FROM notification n JOIN ticket t ON t.id = n.ticket_id JOIN repository r ON r.id = t.repo_id JOIN account o ON o.id = r.owner_id
        WHERE n.account_id = :me AND (NOT r.private OR r.owner_id = :me OR EXISTS (SELECT 1 FROM member m WHERE m.repo_id = r.id AND m.account_id = :me))
        ORDER BY n.unread DESC, n.updated_at DESC LIMIT 100""").param("me", account.id()).query(Notice.class).list();
  }

  public void readAll(Account account) {
    db.sql("UPDATE notification SET unread = false WHERE account_id = ? AND unread").param(account.id()).update();
  }
}
