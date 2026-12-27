package fr.enclume.ci;

import fr.enclume.ApiException;
import fr.enclume.git.Browser;
import fr.enclume.live.Live;
import java.io.IOException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Pipelines d'un dépôt. L'avancement est recalculé depuis l'état des travaux : refaire le calcul ne change rien. */
@Service
public class Pipelines {
  public record Summary(long id, String ref, String sha, String title, String author, String status, String error, OffsetDateTime createdAt, OffsetDateTime finishedAt) {}

  public record Job(long id, String name, String image, List<String> needs, String status, String detail, int attempt, String runner, OffsetDateTime startedAt, OffsetDateTime finishedAt, int logSize) {}

  public record View(Summary pipeline, List<Job> jobs) {}

  public record Log(int attempt, int from, String text, int size) {}

  private record Progress(long id, String name, String[] needs, String status) {}

  private record Chunk(int position, String content) {}

  private static final Set<String> ENDED = Set.of("SUCCESS", "FAILED", "CANCELED", "SKIPPED");
  private static final String SUMMARY = """
      SELECT p.id, p.ref, p.sha, p.title, a.username AS author, p.status, p.error, p.created_at, p.finished_at
      FROM pipeline p LEFT JOIN account a ON a.id = p.author_id
      """;

  private final JdbcClient db;
  private final Live live;
  private final Queue queue;

  Pipelines(JdbcClient db, Live live, Queue queue) {
    this.db = db;
    this.live = live;
    this.queue = queue;
  }

  /** Lance le pipeline décrit dans ce commit, s'il y en a un et si ce commit n'en a pas déjà eu. */
  @Transactional
  public void start(long repoId, String ref, Repository git, RevCommit commit, Long authorId) throws IOException {
    var file = Browser.file(git, commit, PipelineFile.NAME);
    if (file.isEmpty()) return;
    if (db.sql("SELECT count(*) FROM pipeline WHERE repo_id = ? AND sha = ?").params(repoId, commit.name()).query(Integer.class).single() > 0) return;
    List<PipelineFile.Step> steps = List.of();
    String error = null;
    try {
      if (file.get().text() == null) throw new PipelineFile.InvalidFile("Le fichier n'est pas un texte.");
      steps = PipelineFile.parse(file.get().text());
    } catch (PipelineFile.InvalidFile e) {
      error = PipelineFile.NAME + " : " + e.getMessage();
    }
    var title = commit.getShortMessage();
    long id = db.sql("INSERT INTO pipeline (repo_id, ref, sha, title, author_id, status, error, finished_at) VALUES (?, ?, ?, ?, ?, ?, ?, CASE WHEN ?::text IS NULL THEN NULL ELSE now() END) RETURNING id")
        .params(repoId, ref, commit.name(), title.substring(0, Math.min(200, title.length())), authorId, error == null ? "PENDING" : "FAILED", error, error).query(Long.class).single();
    for (var step : steps) {
      db.sql("INSERT INTO job (pipeline_id, name, image, script, needs, timeout_minutes, status) VALUES (?, ?, ?, ?, ?, ?, ?)")
          .params(id, step.name(), step.image(), step.script(), step.needs().toArray(String[]::new), step.timeoutMinutes(), step.needs().isEmpty() ? "READY" : "WAITING").update();
    }
    live.publish(repoId, "pipelines");
    queue.wakeAfterCommit();
  }

  /** Statut du pipeline le plus récent d'un commit. */
  public Optional<String> status(long repoId, String sha) {
    return db.sql("SELECT status FROM pipeline WHERE repo_id = ? AND sha = ? ORDER BY id DESC LIMIT 1").params(repoId, sha).query(String.class).optional();
  }

  public List<Summary> list(long repoId, Long before) {
    return db.sql(SUMMARY + "WHERE p.repo_id = ? AND p.id < ? ORDER BY p.id DESC LIMIT 30").params(repoId, before == null ? Long.MAX_VALUE : before).query(Summary.class).list();
  }

  public Optional<Summary> latest(long repoId, String sha) {
    return db.sql(SUMMARY + "WHERE p.repo_id = ? AND p.sha = ? ORDER BY p.id DESC LIMIT 1").params(repoId, sha).query(Summary.class).optional();
  }

  public View view(long repoId, long id) {
    var pipeline = db.sql(SUMMARY + "WHERE p.repo_id = ? AND p.id = ?").params(repoId, id).query(Summary.class).optional().orElseThrow(() -> ApiException.notFound("Ce pipeline n'existe pas."));
    var jobs = db.sql("SELECT j.*, r.name AS runner FROM job j LEFT JOIN runner r ON r.id = j.runner_id WHERE j.pipeline_id = ? ORDER BY j.id").param(id).query(Pipelines::job).list();
    return new View(pipeline, jobs);
  }

  private static Job job(ResultSet r, int n) throws SQLException {
    return new Job(r.getLong("id"), r.getString("name"), r.getString("image"), List.of((String[]) r.getArray("needs").getArray()), r.getString("status"), r.getString("detail"),
        r.getInt("attempt"), r.getString("runner"), r.getObject("started_at", OffsetDateTime.class), r.getObject("finished_at", OffsetDateTime.class), r.getInt("log_size"));
  }

  public Log log(long repoId, long jobId, int from) {
    var size = db.sql("SELECT j.attempt, j.log_size FROM job j JOIN pipeline p ON p.id = j.pipeline_id WHERE j.id = ? AND p.repo_id = ?").params(jobId, repoId)
        .query((r, n) -> new int[] {r.getInt(1), r.getInt(2)}).optional().orElseThrow(() -> ApiException.notFound("Ce travail n'existe pas."));
    int start = Math.max(0, Math.min(from, size[1]));
    // Les morceaux sont découpés par le serveur ; une page peut demander à partir du milieu de l'un d'eux.
    var chunks = db.sql("SELECT position, content FROM job_log WHERE job_id = ? AND position >= COALESCE((SELECT max(position) FROM job_log WHERE job_id = ? AND position <= ?), 0) ORDER BY position LIMIT 40")
        .params(jobId, jobId, start).query(Chunk.class).list();
    var text = new StringBuilder();
    for (var chunk : chunks) text.append(chunk.position() < start ? chunk.content().substring(Math.min(chunk.content().length(), start - chunk.position())) : chunk.content());
    return new Log(size[0], start, text.toString(), size[1]);
  }

  @Transactional
  public void cancel(long repoId, long id) {
    lock(id).filter(owner -> owner == repoId).orElseThrow(() -> ApiException.notFound("Ce pipeline n'existe pas."));
    db.sql("UPDATE job SET status = 'CANCELED', claim_hash = NULL, finished_at = now() WHERE pipeline_id = ? AND status IN ('WAITING', 'READY', 'RUNNING')").param(id).update();
    advance(id);
  }

  /** Relance ce qui n'a pas réussi ; les travaux réussis gardent leur résultat. */
  @Transactional
  public void retry(long repoId, long id) {
    lock(id).filter(owner -> owner == repoId).orElseThrow(() -> ApiException.notFound("Ce pipeline n'existe pas."));
    var status = db.sql("SELECT status FROM pipeline WHERE id = ?").param(id).query(String.class).single();
    if (!status.equals("FAILED") && !status.equals("CANCELED")) throw ApiException.conflict("Seul un pipeline échoué ou annulé se relance.");
    db.sql("DELETE FROM job_log WHERE job_id IN (SELECT id FROM job WHERE pipeline_id = ? AND status <> 'SUCCESS')").param(id).update();
    int restarted = db.sql("UPDATE job SET status = 'WAITING', detail = NULL, attempt = 0, runner_id = NULL, started_at = NULL, finished_at = NULL, log_size = 0 WHERE pipeline_id = ? AND status <> 'SUCCESS'").param(id).update();
    if (restarted == 0) throw ApiException.conflict("Corrigez d'abord " + PipelineFile.NAME + ", puis envoyez un nouveau commit.");
    db.sql("UPDATE pipeline SET status = 'PENDING', finished_at = NULL WHERE id = ?").param(id).update();
    advance(id);
  }

  private Optional<Long> lock(long id) {
    return db.sql("SELECT repo_id FROM pipeline WHERE id = ? FOR UPDATE").param(id).query(Long.class).optional();
  }

  /** Débloque les travaux dont tout ce qu'ils attendent est fini, puis met à jour le statut du pipeline. */
  @Transactional
  public void advance(long id) {
    var repoId = lock(id);
    if (repoId.isEmpty()) return;
    var jobs = db.sql("SELECT id, name, needs, status FROM job WHERE pipeline_id = ? ORDER BY id").param(id)
        .query((r, n) -> new Progress(r.getLong(1), r.getString(2), (String[]) r.getArray(3).getArray(), r.getString(4))).list();
    if (jobs.isEmpty()) return;
    var status = new HashMap<String, String>();
    jobs.forEach(j -> status.put(j.name(), j.status()));
    var ready = new ArrayList<Long>();
    boolean moved = true;
    while (moved) {
      moved = false;
      for (var job : jobs) {
        if (!status.get(job.name()).equals("WAITING")) continue;
        var needs = java.util.Arrays.stream(job.needs()).map(status::get).toList();
        if (needs.stream().anyMatch(s -> ENDED.contains(s) && !s.equals("SUCCESS"))) {
          db.sql("UPDATE job SET status = 'SKIPPED', finished_at = now() WHERE id = ? AND status = 'WAITING'").param(job.id()).update();
          status.put(job.name(), "SKIPPED");
          moved = true;
        } else if (needs.stream().allMatch("SUCCESS"::equals)) {
          status.put(job.name(), "READY");
          ready.add(job.id());
          moved = true;
        }
      }
    }
    for (long job : ready) db.sql("UPDATE job SET status = 'READY' WHERE id = ? AND status = 'WAITING'").param(job).update();
    var all = status.values();
    var result = all.stream().allMatch(ENDED::contains)
        ? all.contains("CANCELED") ? "CANCELED" : all.stream().allMatch("SUCCESS"::equals) ? "SUCCESS" : "FAILED"
        : all.stream().allMatch(s -> s.equals("READY") || s.equals("WAITING")) ? "PENDING" : "RUNNING";
    db.sql("UPDATE pipeline SET status = ?, finished_at = CASE WHEN ? THEN COALESCE(finished_at, now()) END WHERE id = ?").params(result, ENDED.contains(result), id).update();
    if (!ready.isEmpty()) queue.wakeAfterCommit();
    live.publish(repoId.get(), "pipelines");
    live.publish(repoId.get(), "pipeline:" + id);
  }

  List<Long> unfinished() {
    return db.sql("SELECT id FROM pipeline WHERE status IN ('PENDING', 'RUNNING')").query(Long.class).list();
  }
}
