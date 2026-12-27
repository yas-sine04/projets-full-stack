package fr.enclume.ci;

import fr.enclume.ApiException;
import fr.enclume.Settings;
import fr.enclume.Tokens;
import fr.enclume.live.Live;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Travaux confiés aux exécuteurs. Chacun est confié pour une courte durée, prolongée à chaque nouvelle ; sans nouvelles,
 * il est repris et redonné. Un jeton propre à chaque prise en charge écarte un exécuteur qu'on croyait perdu et qui revient.
 */
@Service
public class Jobs {
  static final int MAX_LOG = 2_000_000;
  private static final int MAX_ATTEMPTS = 2;

  public record Runner(long id, Long repoId, String name) {}

  public record RunnerView(long id, String name, boolean shared, OffsetDateTime seenAt) {}

  public record Claimed(long id, String claim, String repository, String name, String ref, String sha, String image, String script, int timeoutMinutes) {}

  public record Source(long repoId, String sha) {}

  private record Taken(long id, long pipelineId) {}

  private record Held(long pipelineId, long repoId) {}

  private final JdbcClient db;
  private final TransactionTemplate tx;
  private final Pipelines pipelines;
  private final Queue queue;
  private final Live live;
  private final int leaseSeconds;

  Jobs(JdbcClient db, TransactionTemplate tx, Pipelines pipelines, Queue queue, Live live, Settings settings) {
    this.db = db;
    this.tx = tx;
    this.pipelines = pipelines;
    this.queue = queue;
    this.live = live;
    this.leaseSeconds = settings.leaseSeconds();
    if (!settings.runnerToken().isBlank()) {
      if (settings.runnerToken().length() < 20) throw new IllegalStateException("RUNNER_TOKEN doit contenir au moins 20 caractères");
      db.sql("INSERT INTO runner (name, token_hash) VALUES ('commun', ?) ON CONFLICT (token_hash) DO NOTHING").param(Tokens.hash(settings.runnerToken())).update();
    }
  }

  // Exécuteurs

  public List<RunnerView> runners(long repoId) {
    return db.sql("SELECT id, name, repo_id IS NULL AS shared, seen_at FROM runner WHERE repo_id = ? OR repo_id IS NULL ORDER BY id").param(repoId).query(RunnerView.class).list();
  }

  public String addRunner(long repoId, String name) {
    if (name == null || name.isBlank() || name.length() > 60) throw ApiException.invalid("Nommez l'exécuteur (60 caractères au plus).");
    var token = Tokens.create("run_");
    db.sql("INSERT INTO runner (repo_id, name, token_hash) VALUES (?, ?, ?)").params(repoId, name.strip(), Tokens.hash(token)).update();
    return token;
  }

  public void removeRunner(long repoId, long id) {
    db.sql("DELETE FROM runner WHERE id = ? AND repo_id = ?").params(id, repoId).update();
  }

  Runner authenticate(String token) {
    return db.sql("UPDATE runner SET seen_at = now() WHERE token_hash = ? RETURNING id, repo_id, name").param(Tokens.hash(token)).query(Runner.class).optional()
        .orElseThrow(() -> new ApiException(401, "BAD_RUNNER", "Exécuteur inconnu."));
  }

  // Vie d'un travail

  /** Attend un travail pendant une vingtaine de secondes. */
  Optional<Claimed> claim(Runner runner) {
    long deadline = System.nanoTime() + Queue.WAIT;
    while (true) {
      long seen = queue.generation();
      var job = take(runner);
      if (job.isPresent() || !queue.awaitChange(seen, deadline - System.nanoTime())) return job;
    }
  }

  private Optional<Claimed> take(Runner runner) {
    var claim = Tokens.create("");
    var taken = tx.execute(t -> {
      var found = db.sql("""
          UPDATE job SET status = 'RUNNING', runner_id = ?, claim_hash = ?, lease_until = now() + make_interval(secs => ?), attempt = attempt + 1, started_at = now(), log_size = 0
          WHERE id = (SELECT j.id FROM job j JOIN pipeline p ON p.id = j.pipeline_id WHERE j.status = 'READY' AND (?::bigint IS NULL OR p.repo_id = ?::bigint)
                      ORDER BY j.id FOR UPDATE OF j SKIP LOCKED LIMIT 1)
          RETURNING id, pipeline_id""").params(runner.id(), Tokens.hash(claim), leaseSeconds, runner.repoId(), runner.repoId()).query(Taken.class).optional();
      found.ifPresent(j -> db.sql("DELETE FROM job_log WHERE job_id = ?").param(j.id()).update());
      return found;
    });
    if (taken.isEmpty()) return Optional.empty();
    pipelines.advance(taken.get().pipelineId());
    return Optional.of(db.sql("""
        SELECT j.id, ? AS claim, o.username || '/' || r.name AS repository, j.name, p.ref, p.sha, j.image, j.script, j.timeout_minutes
        FROM job j JOIN pipeline p ON p.id = j.pipeline_id JOIN repository r ON r.id = p.repo_id JOIN account o ON o.id = r.owner_id WHERE j.id = ?""")
        .params(claim, taken.get().id()).query(Claimed.class).single());
  }

  Source source(Runner runner, long jobId, String claim) {
    return db.sql("SELECT p.repo_id, p.sha FROM job j JOIN pipeline p ON p.id = j.pipeline_id WHERE j.id = ? AND j.runner_id = ? AND j.claim_hash = ? AND j.status = 'RUNNING'")
        .params(jobId, runner.id(), Tokens.hash(claim)).query(Source.class).optional().orElseThrow(Jobs::lost);
  }

  private static ApiException lost() {
    return new ApiException(410, "JOB_LOST", "Ce travail a été annulé ou confié à un autre exécuteur.");
  }

  /** Ajoute la suite du journal et prolonge la prise en charge. Un envoi répété, déjà enregistré, est ignoré. Renvoie la taille connue. */
  int append(Runner runner, long jobId, String claim, int position, String text) {
    // PostgreSQL refuse le caractère nul. Le remplacer garde la même longueur.
    var content = text.replace('\0', '\uFFFD');
    return tx.execute(t -> {
      var size = db.sql("SELECT log_size FROM job WHERE id = ? AND runner_id = ? AND claim_hash = ? AND status = 'RUNNING' FOR UPDATE").params(jobId, runner.id(), Tokens.hash(claim)).query(Integer.class).optional().orElseThrow(Jobs::lost);
      db.sql("UPDATE job SET lease_until = now() + make_interval(secs => ?) WHERE id = ?").params(leaseSeconds, jobId).update();
      if (content.isEmpty() || position != size) return size;
      if (size + content.length() > MAX_LOG) throw ApiException.invalid("Journal trop long.");
      db.sql("INSERT INTO job_log VALUES (?, ?, ?)").params(jobId, position, content).update();
      db.sql("UPDATE job SET log_size = ? WHERE id = ?").params(size + content.length(), jobId).update();
      live.publish(db.sql("SELECT p.repo_id FROM job j JOIN pipeline p ON p.id = j.pipeline_id WHERE j.id = ?").param(jobId).query(Long.class).single(), "job:" + jobId);
      return size + content.length();
    });
  }

  void finish(Runner runner, long jobId, String claim, boolean success, String detail) {
    end(jobId, "UPDATE job SET status = ?, detail = ?, claim_hash = NULL, finished_at = now() WHERE id = ? AND runner_id = ? AND claim_hash = ? AND status = 'RUNNING' RETURNING pipeline_id",
        success ? "SUCCESS" : "FAILED", detail == null ? null : detail.substring(0, Math.min(300, detail.length())), jobId, runner.id(), Tokens.hash(claim));
  }

  /** L'exécuteur s'arrête : le travail est rendu aussitôt, sans compter comme un essai. */
  void release(Runner runner, long jobId, String claim) {
    end(jobId, "UPDATE job SET status = 'READY', claim_hash = NULL, runner_id = NULL, started_at = NULL, attempt = attempt - 1 WHERE id = ? AND runner_id = ? AND claim_hash = ? AND status = 'RUNNING' RETURNING pipeline_id",
        jobId, runner.id(), Tokens.hash(claim));
    queue.wakeAfterCommit();
  }

  private void end(long jobId, String sql, Object... params) {
    // Deux transactions : verrouiller le travail puis son pipeline croiserait l'ordre d'une annulation. Si la seconde
    // n'a pas lieu, la vérification périodique la rattrape.
    long pipeline = db.sql(sql).params(params).query(Long.class).optional().orElseThrow(Jobs::lost);
    pipelines.advance(pipeline);
    var held = db.sql("SELECT id AS pipeline_id, repo_id FROM pipeline WHERE id = ?").param(pipeline).query(Held.class).single();
    live.publish(held.repoId(), "job:" + jobId);
  }

  /** Reprend les travaux des exécuteurs disparus. */
  @Scheduled(fixedDelay = 3_000)
  void recover() {
    int retried = db.sql("""
        UPDATE job SET status = CASE WHEN attempt < ? THEN 'READY' ELSE 'FAILED' END, claim_hash = NULL, runner_id = NULL,
          finished_at = CASE WHEN attempt < ? THEN NULL ELSE now() END,
          detail = CASE WHEN attempt < ? THEN 'Nouvel essai : l''exécuteur précédent ne répondait plus.' ELSE 'Les exécuteurs successifs ont cessé de répondre.' END
        WHERE status = 'RUNNING' AND (lease_until < now() OR started_at + make_interval(mins => timeout_minutes + 5) < now())""").params(MAX_ATTEMPTS, MAX_ATTEMPTS, MAX_ATTEMPTS).update();
    if (retried > 0) queue.wakeAfterCommit();
    pipelines.unfinished().forEach(id -> {
      if (retried > 0 || stale(id)) pipelines.advance(id);
    });
  }

  /** Vrai si un travail fini n'a pas encore eu ses conséquences. */
  private boolean stale(long pipelineId) {
    return db.sql("""
        SELECT NOT EXISTS (SELECT 1 FROM job WHERE pipeline_id = :id AND status IN ('WAITING', 'READY', 'RUNNING'))
          OR (EXISTS (SELECT 1 FROM job WHERE pipeline_id = :id AND status = 'WAITING') AND NOT EXISTS (SELECT 1 FROM job WHERE pipeline_id = :id AND status IN ('READY', 'RUNNING')))""")
        .param("id", pipelineId).query(Boolean.class).single();
  }
}
