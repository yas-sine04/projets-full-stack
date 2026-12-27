package fr.enclume.ticket;

import fr.enclume.ApiException;
import fr.enclume.account.Account;
import fr.enclume.ci.Pipelines;
import fr.enclume.git.Browser;
import fr.enclume.git.GitStore;
import fr.enclume.git.Refs;
import fr.enclume.git.Writer;
import fr.enclume.live.Live;
import fr.enclume.repo.Repo;
import fr.enclume.repo.Repositories;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Aligne la base sur le dépôt Git, qui fait foi. Les conséquences d'un envoi (pipelines, demandes mises à jour ou
 * fusionnées, tickets fermés) sont déduites de la différence entre les références actuelles et les dernières connues.
 * Un arrêt entre l'écriture dans Git et celle en base est donc rattrapé au passage suivant, une seule fois.
 */
@Service
public class PullSync {
  private static final Logger LOG = LoggerFactory.getLogger(PullSync.class);

  public enum Strategy { MERGE, SQUASH }

  private record OpenPull(long id, int number, String source, String target, String headSha, String mergeSha, Long mergedBy) {}

  private record KnownRef(String name, String sha) {}

  private final JdbcClient db;
  private final TransactionTemplate tx;
  private final GitStore git;
  private final Repositories repositories;
  private final Tickets tickets;
  private final Pulls pulls;
  private final Pipelines pipelines;
  private final Live live;

  PullSync(JdbcClient db, TransactionTemplate tx, GitStore git, Repositories repositories, Tickets tickets, Pulls pulls, Pipelines pipelines, Live live) {
    this.db = db;
    this.tx = tx;
    this.git = git;
    this.repositories = repositories;
    this.tickets = tickets;
    this.pulls = pulls;
    this.pipelines = pipelines;
    this.live = live;
  }

  /** actor est la personne à l'origine du changement, ou null si on ne la connaît plus. */
  public void sync(long repoId, Account actor) {
    git.lock(repoId).lock();
    try {
      git.with(repoId, r -> {
        tx.executeWithoutResult(x -> {
          try {
            apply(repositories.byId(repoId), r, actor);
          } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
          }
        });
        return null;
      });
    } finally {
      git.lock(repoId).unlock();
    }
  }

  /** Rattrape ce qu'un arrêt du serveur aurait laissé en suspens. */
  public void syncAll() {
    for (long id : repositories.ids()) {
      try {
        sync(id, null);
      } catch (RuntimeException e) {
        LOG.error("Synchronisation du dépôt {}", id, e);
      }
    }
  }

  private void apply(Repo repo, Repository r, Account actor) throws IOException {
    Map<String, String> known = new TreeMap<>();
    db.sql("SELECT name, sha FROM known_ref WHERE repo_id = ?").param(repo.id()).query(KnownRef.class).list().forEach(k -> known.put(k.name(), k.sha()));
    var current = Refs.all(r);
    if (known.equals(current)) return;
    var moved = new LinkedHashMap<String, String>();
    current.forEach((name, sha) -> {
      if (!sha.equals(known.get(name))) moved.put(name, sha);
    });
    var gone = known.keySet().stream().filter(name -> !current.containsKey(name)).toList();
    for (var ref : moved.entrySet()) {
      db.sql("INSERT INTO known_ref VALUES (?, ?, ?) ON CONFLICT (repo_id, name) DO UPDATE SET sha = EXCLUDED.sha").params(repo.id(), ref.getKey(), ref.getValue()).update();
      Refs.commit(r, ObjectId.fromString(ref.getValue())).ifPresent(commit -> moved(repo, r, ref.getKey(), known.get(ref.getKey()), commit, actor));
    }
    for (var name : gone) db.sql("DELETE FROM known_ref WHERE repo_id = ? AND name = ?").params(repo.id(), name).update();
    // Après les déplacements : fusionner puis supprimer la branche ne doit pas passer pour un abandon.
    for (var name : gone) {
      if (!name.startsWith(Constants.R_HEADS)) continue;
      for (var pull : open(repo, "source", name.substring(Constants.R_HEADS.length()))) tickets.setOpen(repo, tickets.ref(repo, pull.number()), actor, false, "La branche source a été supprimée.");
    }
    repositories.touch(repo.id());
    live.publish(repo.id(), "code");
  }

  private void moved(Repo repo, Repository r, String ref, String before, RevCommit commit, Account actor) {
    try {
      if (ref.startsWith(Constants.R_HEADS)) {
        var branch = ref.substring(Constants.R_HEADS.length());
        for (var pull : open(repo, "source", branch)) updated(repo, r, pull, commit, actor);
        for (var pull : open(repo, "target", branch)) mergedInto(repo, r, pull, before, commit, actor);
        if (branch.equals(repo.defaultBranch()) && before != null) {
          for (var c : Browser.between(r, ObjectId.fromString(before), commit, 500)) tickets.closeMentioned(repo, actor, c.title() + "\n" + c.body(), "Commit " + c.sha().substring(0, 8) + ".");
        }
      }
      pipelines.start(repo.id(), ref, r, commit, actor == null ? null : actor.id());
    } catch (IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }

  /** Une demande rouverte reprend l'état actuel de sa branche. */
  void reopened(Repo repo, int number, Account actor) {
    git.lock(repo.id()).lock();
    try {
      git.with(repo.id(), r -> {
        var pull = pulls.pull(tickets.ref(repo, number));
        var head = Refs.branch(r, pull.source());
        if (head.isEmpty()) {
          tx.executeWithoutResult(x -> tickets.setOpen(repo, tickets.ref(repo, number), actor, false, "La branche source n'existe plus."));
          throw ApiException.conflict("La branche « " + pull.source() + " » n'existe plus : la demande reste fermée.");
        }
        for (var open : open(repo, "source", pull.source())) {
          if (open.number() == number) tx.executeWithoutResult(x -> {
            try {
              updated(repo, r, open, head.get(), actor);
            } catch (IOException e) {
              throw new java.io.UncheckedIOException(e);
            }
          });
        }
        return null;
      });
    } finally {
      git.lock(repo.id()).unlock();
    }
  }

  private List<OpenPull> open(Repo repo, String column, String branch) {
    return db.sql("SELECT t.id, t.number, p.source, p.target, p.head_sha, p.merge_sha, p.merged_by FROM pull p JOIN ticket t ON t.id = p.ticket_id WHERE t.repo_id = ? AND t.state = 'OPEN' AND p." + column + " = ? ORDER BY t.id")
        .params(repo.id(), branch).query(OpenPull.class).list();
  }

  private void updated(Repo repo, Repository r, OpenPull pull, RevCommit head, Account actor) throws IOException {
    if (pull.headSha().equals(head.name())) return;
    var target = Refs.branch(r, pull.target());
    var base = target.isEmpty() ? null : Refs.mergeBase(r, target.get(), head).orElse(null);
    db.sql("UPDATE pull SET head_sha = ?, base_sha = COALESCE(?, base_sha) WHERE ticket_id = ?").params(head.name(), base == null ? null : base.name(), pull.id()).update();
    Pulls.keepHead(r, pull.number(), head, actor);
    var count = Browser.between(r, ObjectId.fromString(pull.headSha()), head, Pulls.MAX_COMMITS).size();
    tickets.add(tickets.ref(repo, pull.number()), actor == null ? null : actor.id(), "PUSH", count + (count > 1 ? " nouveaux commits" : " nouveau commit"), head.name());
  }

  /** Fusion faite ici (commit préparé) ou ailleurs puis envoyée : la cible contient désormais la demande. */
  private void mergedInto(Repo repo, Repository r, OpenPull pull, String before, RevCommit target, Account actor) throws IOException {
    boolean here = pull.mergeSha() != null && Refs.isAncestor(r, ObjectId.fromString(pull.mergeSha()), target);
    var head = ObjectId.fromString(db.sql("SELECT head_sha FROM pull WHERE ticket_id = ?").param(pull.id()).query(String.class).single());
    if (!here && !Refs.isAncestor(r, head, target)) return;
    var by = here ? pull.mergedBy() : actor == null ? null : Long.valueOf(actor.id());
    if (!here && before != null) {
      var base = Refs.commit(r, ObjectId.fromString(before)).isEmpty() ? null : Refs.mergeBase(r, ObjectId.fromString(before), head).orElse(null);
      db.sql("UPDATE pull SET base_sha = COALESCE(?, base_sha), merge_sha = ?, merged_by = ? WHERE ticket_id = ?").params(base == null ? null : base.name(), target.name(), by, pull.id()).update();
    }
    db.sql("UPDATE ticket SET state = 'MERGED' WHERE id = ?").param(pull.id()).update();
    var t = tickets.ref(repo, pull.number());
    tickets.add(t, by, "MERGE", "", here ? pull.mergeSha() : target.name());
    tickets.notify(repo, t, by == null ? 0 : by, "Fusionnée dans " + pull.target(), "");
    if (pull.target().equals(repo.defaultBranch())) tickets.closeMentioned(repo, actor, t.body(), "Demande de fusion #" + t.number() + ".");
  }

  /**
   * Fusionne. Le commit est d'abord fabriqué et noté en base, puis la branche est déplacée si elle n'a pas bougé
   * entre-temps, enfin sync constate la fusion.
   */
  public void merge(Repo repo, Account actor, int number, Strategy strategy, String expectedHead, boolean deleteSource) {
    git.lock(repo.id()).lock();
    try {
      sync(repo.id(), actor);
      var t = tickets.ref(repo, number);
      var pull = pulls.pull(t);
      if (!t.isOpen()) throw ApiException.conflict("Cette demande n'est plus ouverte.");
      if (!pull.headSha().equals(expectedHead)) throw ApiException.conflict("De nouveaux commits sont arrivés. Relisez-les avant de fusionner.");
      git.with(repo.id(), r -> {
        var status = pulls.merge(repo, r, pull);
        if (!status.blockers().isEmpty()) throw ApiException.conflict(status.blockers().getFirst());
        var target = Refs.branch(r, pull.target()).orElseThrow();
        var head = Refs.resolve(r, pull.headSha()).orElseThrow();
        var base = Refs.mergeBase(r, target, head).orElseThrow();
        var tree = Writer.merge(r, target, head).tree();
        var title = strategy == Strategy.MERGE ? "Fusionne " + pull.source() + " (#" + number + ")\n\n" + t.title() : t.title() + " (#" + number + ")\n\n" + t.body();
        var commit = Writer.commit(r, tree, strategy == Strategy.MERGE ? List.of(target, head) : List.of(target), Pulls.ident(actor), title);
        db.sql("UPDATE pull SET merge_sha = ?, base_sha = ?, merged_by = ? WHERE ticket_id = ?").params(commit.name(), base.name(), actor.id(), t.id()).update();
        if (!Refs.move(r, Constants.R_HEADS + pull.target(), target, commit, Pulls.ident(actor), "fusion de #" + number)) {
          throw ApiException.conflict("« " + pull.target() + " » vient de changer. Réessayez.");
        }
        sync(repo.id(), actor);
        if (deleteSource && !pull.source().equals(repo.defaultBranch()) && repositories.protection(repo.id(), pull.source()).isEmpty()) {
          var source = Refs.branch(r, pull.source());
          // Des commits envoyés entre-temps ne doivent pas disparaître avec la branche.
          if (source.isPresent() && source.get().equals(head)) {
            Refs.delete(r, Constants.R_HEADS + pull.source());
            sync(repo.id(), actor);
          }
        }
        return null;
      });
    } finally {
      git.lock(repo.id()).unlock();
    }
  }
}
