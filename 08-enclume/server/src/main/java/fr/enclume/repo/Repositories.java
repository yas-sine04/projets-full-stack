package fr.enclume.repo;

import fr.enclume.ApiException;
import fr.enclume.account.Account;
import fr.enclume.account.Accounts;
import fr.enclume.account.Viewer;
import fr.enclume.git.GitStore;
import fr.enclume.git.Refs;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Dépôts, membres et protections. Toute lecture d'un dépôt passe par get, seul endroit où l'accès est décidé. */
@Service
public class Repositories {
  public record Summary(String owner, String name, String description, boolean isPrivate, OffsetDateTime updatedAt) {}

  public record Member(long id, String username, String name, Role role, boolean owner) {}

  public record Protection(String branch, int approvals, boolean requireCi) {}

  private static final String SELECT = """
      SELECT r.id, r.owner_id, o.username AS owner, r.name, r.description, r.private AS is_private, r.default_branch,
             CASE WHEN r.owner_id = ? THEN 'ADMIN' ELSE m.role END AS role
      FROM repository r JOIN account o ON o.id = r.owner_id LEFT JOIN member m ON m.repo_id = r.id AND m.account_id = ?
      """;

  private final JdbcClient db;
  private final Accounts accounts;
  private final GitStore git;

  Repositories(JdbcClient db, Accounts accounts, GitStore git) {
    this.db = db;
    this.accounts = accounts;
    this.git = git;
  }

  public Optional<Repo> find(Viewer viewer, String owner, String name) {
    return db.sql(SELECT + "WHERE o.username = lower(?) AND r.name = lower(?)").params(viewer.id(), viewer.id(), owner, name)
        .query(Repo.class).optional().filter(r -> r.allows(Role.READ));
  }

  public Repo byId(long id) {
    return db.sql(SELECT + "WHERE r.id = ?").params(0, 0, id).query(Repo.class).single();
  }

  /** Un dépôt privé auquel on n'a pas accès se comporte comme s'il n'existait pas. */
  public Repo get(Viewer viewer, String owner, String name, Role wanted) {
    var repo = find(viewer, owner, name).orElseThrow(() -> ApiException.notFound("Ce dépôt n'existe pas, ou vous n'y avez pas accès."));
    if (!repo.allows(wanted)) {
      viewer.require();
      throw ApiException.forbidden(wanted == Role.ADMIN ? "Cette action est réservée aux administrateurs du dépôt." : "Vous n'avez pas le droit d'écrire dans ce dépôt.");
    }
    return repo;
  }

  public List<Summary> list(Viewer viewer, String text) {
    return db.sql("""
        SELECT o.username AS owner, r.name, r.description, r.private AS is_private, r.updated_at
        FROM repository r JOIN account o ON o.id = r.owner_id
        WHERE CASE WHEN :text = '' THEN r.owner_id = :me OR EXISTS (SELECT 1 FROM member m WHERE m.repo_id = r.id AND m.account_id = :me)
              ELSE (NOT r.private OR r.owner_id = :me OR EXISTS (SELECT 1 FROM member m WHERE m.repo_id = r.id AND m.account_id = :me))
                   AND strpos(o.username || '/' || r.name || ' ' || lower(r.description), lower(:text)) > 0 END
        ORDER BY r.updated_at DESC LIMIT 100""").param("text", text.strip()).param("me", viewer.id()).query(Summary.class).list();
  }

  public Repo create(Account owner, String name, String description, boolean isPrivate) {
    name = name.strip().toLowerCase(Locale.ROOT);
    if (!name.matches("[a-z0-9_][a-z0-9._-]{0,59}") || name.endsWith(".git")) throw ApiException.invalid("Le nom se compose de lettres sans accent, chiffres, points, tirets et soulignés (60 au plus).");
    long id;
    try {
      id = db.sql("INSERT INTO repository (owner_id, name, description, private) VALUES (?, ?, ?, ?) RETURNING id")
          .params(owner.id(), name, description(description), isPrivate).query(Long.class).single();
    } catch (DuplicateKeyException e) {
      throw ApiException.conflict("Vous avez déjà un dépôt de ce nom.");
    }
    try {
      git.create(id, "main");
    } catch (RuntimeException e) {
      db.sql("DELETE FROM repository WHERE id = ?").param(id).update();
      throw e;
    }
    return byId(id);
  }

  private static String description(String text) {
    if (text == null) return "";
    if (text.length() > 300) throw ApiException.invalid("La description contient au plus 300 caractères.");
    return text.strip();
  }

  public void update(Repo repo, String description, Boolean isPrivate, String defaultBranch) {
    if (defaultBranch != null && !defaultBranch.equals(repo.defaultBranch())) {
      if (!git.with(repo.id(), r -> Refs.branch(r, defaultBranch).isPresent())) throw ApiException.notFound("La branche « " + defaultBranch + " » n'existe pas.");
      git.setDefaultBranch(repo.id(), defaultBranch);
    }
    db.sql("UPDATE repository SET description = ?, private = ?, default_branch = ? WHERE id = ?").params(description == null ? repo.description() : description(description),
        isPrivate == null ? repo.isPrivate() : isPrivate, defaultBranch == null ? repo.defaultBranch() : defaultBranch, repo.id()).update();
  }

  public void delete(Repo repo) {
    // La base d'abord, en notant le dossier à effacer : l'entretien périodique s'en charge si la suite échoue.
    db.sql("WITH gone AS (DELETE FROM repository WHERE id = ? RETURNING id) INSERT INTO removed_repository SELECT id FROM gone").param(repo.id()).update();
    eraseRemoved();
  }

  /** Efface du disque les dépôts supprimés. */
  public void eraseRemoved() {
    for (long id : db.sql("SELECT id FROM removed_repository").query(Long.class).list()) {
      git.delete(id);
      db.sql("DELETE FROM removed_repository WHERE id = ?").param(id).update();
    }
  }

  public List<Long> ids() {
    return db.sql("SELECT id FROM repository ORDER BY id").query(Long.class).list();
  }

  public void touch(long repoId) {
    db.sql("UPDATE repository SET updated_at = now() WHERE id = ?").param(repoId).update();
  }

  public List<Member> members(Repo repo) {
    return db.sql("""
        SELECT id, username, name, 'ADMIN' AS role, true AS owner FROM account WHERE id = ?
        UNION ALL SELECT a.id, a.username, a.name, m.role, false FROM member m JOIN account a ON a.id = m.account_id WHERE m.repo_id = ?
        ORDER BY owner DESC, username""").params(repo.ownerId(), repo.id()).query(Member.class).list();
  }

  public void setMember(Repo repo, String username, Role role) {
    var account = accounts.byUsername(username);
    if (account.id() == repo.ownerId()) throw ApiException.conflict("Le propriétaire est toujours administrateur.");
    db.sql("INSERT INTO member VALUES (?, ?, ?) ON CONFLICT (repo_id, account_id) DO UPDATE SET role = EXCLUDED.role").params(repo.id(), account.id(), role.name()).update();
  }

  @Transactional
  public void removeMember(Repo repo, long accountId) {
    db.sql("DELETE FROM member WHERE repo_id = ? AND account_id = ?").params(repo.id(), accountId).update();
    db.sql("DELETE FROM assignee a USING ticket t WHERE t.id = a.ticket_id AND t.repo_id = ? AND a.account_id = ?").params(repo.id(), accountId).update();
  }

  public List<Protection> protections(long repoId) {
    return db.sql("SELECT branch, approvals, require_ci FROM protection WHERE repo_id = ? ORDER BY branch").param(repoId).query(Protection.class).list();
  }

  public Optional<Protection> protection(long repoId, String branch) {
    return db.sql("SELECT branch, approvals, require_ci FROM protection WHERE repo_id = ? AND branch = ?").params(repoId, branch).query(Protection.class).optional();
  }

  public void protect(Repo repo, String branch, int approvals, boolean requireCi) {
    if (!Refs.validBranch(branch)) throw ApiException.invalid("Nom de branche invalide.");
    if (approvals < 0 || approvals > 10) throw ApiException.invalid("Demandez entre 0 et 10 approbations.");
    db.sql("INSERT INTO protection VALUES (?, ?, ?, ?) ON CONFLICT (repo_id, branch) DO UPDATE SET approvals = EXCLUDED.approvals, require_ci = EXCLUDED.require_ci")
        .params(repo.id(), branch, approvals, requireCi).update();
  }

  public void unprotect(Repo repo, String branch) {
    db.sql("DELETE FROM protection WHERE repo_id = ? AND branch = ?").params(repo.id(), branch).update();
  }
}
