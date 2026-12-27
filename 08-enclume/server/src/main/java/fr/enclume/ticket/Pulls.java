package fr.enclume.ticket;

import fr.enclume.ApiException;
import fr.enclume.account.Account;
import fr.enclume.account.Viewer;
import fr.enclume.ci.Pipelines;
import fr.enclume.git.Browser;
import fr.enclume.git.CommitInfo;
import fr.enclume.git.Diffs;
import fr.enclume.git.GitStore;
import fr.enclume.git.Refs;
import fr.enclume.git.Writer;
import fr.enclume.repo.Repo;
import fr.enclume.repo.Repositories;
import fr.enclume.repo.Role;
import fr.enclume.text.Markdown;
import java.io.IOException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Demandes de fusion : contenu, relecture et conditions de fusion. */
@Service
public class Pulls {
  static final int MAX_COMMITS = 250;

  /** Conditions de fusion. blockers est vide quand la fusion est possible. */
  public record Merge(List<String> conflicts, int approvals, int approvalsRequired, List<String> objections, String ci, boolean ciRequired, List<String> blockers) {}

  public record View(String source, String target, String head, String base, boolean sourceExists, String mergedBy, Merge merge, Pipelines.Summary pipeline) {}

  public record Changes(String base, String head, List<CommitInfo> commits, Diffs.Diff diff) {}

  public record Comment(long id, String author, String html, OffsetDateTime createdAt) {}

  /** line est la position actuelle ; null si la ligne a changé depuis. */
  public record Thread(long id, String path, boolean oldSide, Integer line, int originalLine, String excerpt, boolean resolved, List<Comment> comments) {}

  record Pull(long ticketId, String source, String target, String headSha, String baseSha, String mergeSha, Long mergedBy) {}

  private record Verdict(long authorId, String author, String kind, String sha) {}

  private record StoredThread(long id, String path, boolean oldSide, int line, String sha, String excerpt, boolean resolved) {}

  private record StoredComment(long id, long threadId, String author, String body, OffsetDateTime createdAt) {}

  private final JdbcClient db;
  private final TransactionTemplate tx;
  private final Tickets tickets;
  private final Repositories repositories;
  private final Pipelines pipelines;
  private final GitStore git;
  /** Un même couple de commits donne toujours le même résultat. */
  private final Map<String, List<String>> conflicts = Collections.synchronizedMap(new LinkedHashMap<>(64, 0.75f, true) {
    @Override
    protected boolean removeEldestEntry(Map.Entry<String, List<String>> eldest) {
      return size() > 2_000;
    }
  });

  Pulls(JdbcClient db, TransactionTemplate tx, Tickets tickets, Repositories repositories, Pipelines pipelines, GitStore git) {
    this.db = db;
    this.tx = tx;
    this.tickets = tickets;
    this.repositories = repositories;
    this.pipelines = pipelines;
    this.git = git;
  }

  // Lecture

  Pull pull(Tickets.Ref t) {
    if (!t.isPull()) throw ApiException.notFound("#" + t.number() + " n'est pas une demande de fusion.");
    return db.sql("SELECT * FROM pull WHERE ticket_id = ?").param(t.id()).query(Pull.class).single();
  }

  /** Ce qu'apporte une branche par rapport à une autre, avant ou après avoir ouvert une demande. */
  public Changes compare(Repo repo, String target, String source) {
    return git.with(repo.id(), r -> {
      var to = branch(r, target);
      var from = branch(r, source);
      var base = Refs.mergeBase(r, to, from).orElse(null);
      return changes(r, base, from);
    });
  }

  private static RevCommit branch(Repository r, String name) throws IOException {
    return Refs.branch(r, name).orElseThrow(() -> ApiException.notFound("La branche « " + name + " » n'existe pas."));
  }

  private static Changes changes(Repository r, RevCommit base, RevCommit head) throws IOException {
    return new Changes(base == null ? null : base.name(), head.name(), Browser.between(r, base, head, MAX_COMMITS), Diffs.between(r, base, head));
  }

  public Changes changes(Repo repo, int number) {
    var pull = pull(tickets.ref(repo, number));
    return git.with(repo.id(), r -> changes(r, base(r, pull), head(r, pull)));
  }

  private static RevCommit head(Repository r, Pull pull) throws IOException {
    return Refs.resolve(r, pull.headSha()).orElseThrow(() -> ApiException.notFound("Les commits de cette demande ont disparu."));
  }

  /** Point de départ : là où la branche s'est séparée de sa cible, ou celui retenu à la fusion. */
  private RevCommit base(Repository r, Pull pull) throws IOException {
    if (pull.baseSha() != null && !isOpen(pull)) return Refs.resolve(r, pull.baseSha()).orElse(null);
    var target = Refs.branch(r, pull.target());
    if (target.isEmpty()) return pull.baseSha() == null ? null : Refs.resolve(r, pull.baseSha()).orElse(null);
    return Refs.mergeBase(r, target.get(), head(r, pull)).orElse(null);
  }

  private boolean isOpen(Pull pull) {
    return db.sql("SELECT state = 'OPEN' FROM ticket WHERE id = ?").param(pull.ticketId()).query(Boolean.class).single();
  }

  public View view(Repo repo, int number) {
    var t = tickets.ref(repo, number);
    var pull = pull(t);
    return git.with(repo.id(), r -> {
      var base = base(r, pull);
      var mergedBy = pull.mergedBy() == null ? null : db.sql("SELECT username FROM account WHERE id = ?").param(pull.mergedBy()).query(String.class).single();
      return new View(pull.source(), pull.target(), pull.headSha(), base == null ? null : base.name(), Refs.branch(r, pull.source()).isPresent(), mergedBy,
          t.isOpen() ? merge(repo, r, pull) : null, pipelines.latest(repo.id(), pull.headSha()).orElse(null));
    });
  }

  Merge merge(Repo repo, Repository r, Pull pull) throws IOException {
    var target = Refs.branch(r, pull.target());
    var rules = repositories.protection(repo.id(), pull.target());
    int required = rules.map(Repositories.Protection::approvals).orElse(0);
    boolean ciRequired = rules.map(Repositories.Protection::requireCi).orElse(false);
    var ci = pipelines.status(repo.id(), pull.headSha()).orElse(null);
    // Dernier avis de chaque personne qui a encore le droit d'écrire. Une approbation ne vaut que pour le commit relu.
    var verdicts = db.sql("""
        SELECT DISTINCT ON (e.author_id) e.author_id, a.username AS author, e.kind, e.sha FROM entry e JOIN account a ON a.id = e.author_id JOIN ticket t ON t.id = e.ticket_id
        JOIN repository r ON r.id = t.repo_id LEFT JOIN member m ON m.repo_id = r.id AND m.account_id = e.author_id
        WHERE e.ticket_id = ? AND e.kind IN ('APPROVE', 'REQUEST_CHANGES') AND (r.owner_id = e.author_id OR m.role IN ('WRITE', 'ADMIN'))
        ORDER BY e.author_id, e.id DESC""").param(pull.ticketId()).query(Verdict.class).list();
    int approvals = (int) verdicts.stream().filter(v -> v.kind().equals("APPROVE") && v.sha().equals(pull.headSha())).count();
    var objections = verdicts.stream().filter(v -> v.kind().equals("REQUEST_CHANGES")).map(Verdict::author).toList();
    var blockers = new ArrayList<String>();
    List<String> files = List.of();
    if (target.isEmpty()) blockers.add("La branche « " + pull.target() + " » n'existe plus.");
    else {
      files = conflicts(repo, r, target.get(), head(r, pull));
      if (!files.isEmpty()) blockers.add("Il y a des conflits avec « " + pull.target() + " ».");
    }
    if (!objections.isEmpty()) blockers.add("Des corrections sont demandées par " + String.join(", ", objections) + ".");
    if (approvals < required) blockers.add("Il manque " + (required - approvals) + (required - approvals > 1 ? " approbations" : " approbation") + " sur le dernier commit.");
    if (ciRequired && !"SUCCESS".equals(ci)) blockers.add(ci == null ? "Un pipeline réussi est exigé, mais ce commit n'en a pas." : ci.equals("PENDING") || ci.equals("RUNNING") ? "Le pipeline n'est pas terminé." : "Le pipeline n'a pas réussi.");
    return new Merge(files, approvals, required, objections, ci, ciRequired, blockers);
  }

  private List<String> conflicts(Repo repo, Repository r, RevCommit target, RevCommit head) throws IOException {
    var key = repo.id() + ":" + target.name() + ":" + head.name();
    var known = conflicts.get(key);
    if (known == null) {
      known = Writer.merge(r, target, head).conflicts();
      conflicts.put(key, known);
    }
    return known;
  }

  // Ouverture et relecture

  public int create(Repo repo, Viewer viewer, String source, String target, String title, String body) {
    var author = viewer.require();
    if (source == null || target == null || source.equals(target)) throw ApiException.invalid("Choisissez deux branches différentes.");
    git.lock(repo.id()).lock();
    try {
      return git.with(repo.id(), r -> {
        var head = branch(r, source);
        var base = Refs.mergeBase(r, branch(r, target), head).orElseThrow(() -> ApiException.conflict("Ces branches n'ont aucun historique commun."));
        if (base.equals(head)) throw ApiException.conflict("« " + source + " » n'apporte rien de nouveau à « " + target + " ».");
        int number = tx.execute(x -> {
          var existing = db.sql("SELECT t.number FROM pull p JOIN ticket t ON t.id = p.ticket_id WHERE t.repo_id = ? AND t.state = 'OPEN' AND p.source = ? AND p.target = ?").params(repo.id(), source, target).query(Integer.class).optional();
          if (existing.isPresent()) throw ApiException.conflict("La demande #" + existing.get() + " existe déjà pour ces branches.");
          var t = tickets.insert(repo, author, true, title, body);
          db.sql("INSERT INTO pull (ticket_id, source, target, head_sha, base_sha) VALUES (?, ?, ?, ?, ?)").params(t.id(), source, target, head.name(), base.name()).update();
          return t.number();
        });
        keepHead(r, number, head, author);
        return number;
      });
    } finally {
      git.lock(repo.id()).unlock();
    }
  }

  /** Garde les commits relus même si la branche est supprimée. Permet aussi « git fetch origin refs/pull/12/head ». */
  public static void keepHead(Repository r, int number, RevCommit head, Account by) throws IOException {
    var name = "refs/pull/" + number + "/head";
    var current = r.exactRef(name);
    Refs.move(r, name, current == null ? null : current.getObjectId(), head, ident(by), "demande de fusion");
  }

  /** L'adresse e-mail du compte n'est pas inscrite dans l'historique, que tout le monde peut copier. */
  public static PersonIdent ident(Account account) {
    return account == null ? new PersonIdent("Enclume", "enclume@noreply.enclume.invalid") : new PersonIdent(account.name(), account.username() + "@noreply.enclume.invalid");
  }

  public void review(Repo repo, Viewer viewer, int number, boolean approve, String body, String sha) {
    var author = viewer.require();
    var t = tickets.ref(repo, number);
    if (!t.isOpen()) throw ApiException.conflict("Cette demande n'est plus ouverte.");
    if (t.authorId() == author.id()) throw ApiException.forbidden("On ne relit pas sa propre demande.");
    if (!approve && Tickets.body(body).isEmpty()) throw ApiException.invalid("Expliquez ce qu'il faut corriger.");
    tx.executeWithoutResult(x -> {
      var pull = db.sql("SELECT * FROM pull WHERE ticket_id = ? FOR UPDATE").param(t.id()).query(Pull.class).optional().orElseThrow(() -> ApiException.notFound("Ce n'est pas une demande de fusion."));
      if (!pull.headSha().equals(sha)) throw ApiException.conflict("De nouveaux commits sont arrivés. Relisez-les avant de donner votre avis.");
      tickets.add(t, author.id(), approve ? "APPROVE" : "REQUEST_CHANGES", Tickets.body(body), sha);
      tickets.notify(repo, t, author.id(), author.username() + (approve ? " a approuvé" : " demande des corrections"), Tickets.body(body));
    });
  }

  // Discussions sur les lignes

  public List<Thread> threads(Repo repo, int number) {
    var pull = pull(tickets.ref(repo, number));
    var stored = db.sql("SELECT id, path, old_side, line, sha, excerpt, resolved FROM thread WHERE ticket_id = ? ORDER BY id").param(pull.ticketId()).query(StoredThread.class).list();
    if (stored.isEmpty()) return List.of();
    var context = Tickets.context(repo);
    var comments = new LinkedHashMap<Long, List<Comment>>();
    db.sql("SELECT c.id, c.thread_id, a.username AS author, c.body, c.created_at FROM thread_comment c JOIN account a ON a.id = c.author_id JOIN thread t ON t.id = c.thread_id WHERE t.ticket_id = ? ORDER BY c.id")
        .param(pull.ticketId()).query(StoredComment.class).list().forEach(c -> comments.computeIfAbsent(c.threadId(), x -> new ArrayList<>()).add(new Comment(c.id(), c.author(), Markdown.html(c.body(), context), c.createdAt())));
    return git.with(repo.id(), r -> {
      var head = head(r, pull);
      var base = base(r, pull);
      var result = new ArrayList<Thread>();
      for (var s : stored) {
        var written = Refs.resolve(r, s.sha());
        var shown = s.oldSide() ? base : head;
        var line = written.isEmpty() || shown == null ? null : Diffs.follow(r, written.get(), shown, s.path(), s.line()).orElse(null);
        result.add(new Thread(s.id(), s.path(), s.oldSide(), line, s.line(), s.excerpt(), s.resolved(), comments.getOrDefault(s.id(), List.of())));
      }
      return result;
    });
  }

  /** sha : commit affiché au moment de commenter (tête de la demande, ou son point de départ pour l'ancienne version). */
  public void openThread(Repo repo, Viewer viewer, int number, String path, boolean oldSide, int line, String sha, String body) {
    var author = viewer.require();
    var t = tickets.ref(repo, number);
    pull(t);
    if (path == null || sha == null || !sha.matches("[0-9a-f]{40}") || Tickets.body(body).isEmpty()) throw ApiException.invalid("Écrivez un commentaire sur une ligne.");
    var excerpt = git.with(repo.id(), r -> {
      var commit = Refs.resolve(r, sha);
      return commit.isEmpty() ? java.util.Optional.<String>empty() : Diffs.excerpt(r, commit.get(), path, line);
    }).orElseThrow(() -> ApiException.notFound("Cette ligne n'existe pas."));
    tx.executeWithoutResult(x -> {
      long id = db.sql("INSERT INTO thread (ticket_id, path, old_side, line, sha, excerpt) VALUES (?, ?, ?, ?, ?, ?) RETURNING id").params(t.id(), path, oldSide, line, sha, excerpt.replace("\0", "")).query(Long.class).single();
      write(repo, t, author, id, body, " a commenté " + path);
    });
  }

  private void write(Repo repo, Tickets.Ref t, Account author, long thread, String body, String what) {
    db.sql("INSERT INTO thread_comment (thread_id, author_id, body) VALUES (?, ?, ?)").params(thread, author.id(), Tickets.body(body)).update();
    tickets.changed(t);
    tickets.notify(repo, t, author.id(), author.username() + what, Tickets.body(body));
  }

  public void reply(Repo repo, Viewer viewer, int number, long thread, String body) {
    var author = viewer.require();
    var t = tickets.ref(repo, number);
    if (Tickets.body(body).isEmpty()) throw ApiException.invalid("Écrivez une réponse.");
    tx.executeWithoutResult(x -> {
      var path = db.sql("SELECT path FROM thread WHERE id = ? AND ticket_id = ?").params(thread, t.id()).query(String.class).optional().orElseThrow(() -> ApiException.notFound("Cette discussion n'existe pas."));
      write(repo, t, author, thread, body, " a répondu à propos de " + path);
    });
  }

  public void resolve(Repo repo, Viewer viewer, int number, long thread, boolean resolved) {
    var t = tickets.ref(repo, number);
    if (t.authorId() != viewer.require().id() && !repo.allows(Role.WRITE)) throw ApiException.forbidden("Seules la personne qui a ouvert la demande et l'équipe peuvent clore une discussion.");
    db.sql("UPDATE thread SET resolved = ? WHERE id = ? AND ticket_id = ?").params(resolved, thread, t.id()).update();
    tickets.changed(t);
  }
}
