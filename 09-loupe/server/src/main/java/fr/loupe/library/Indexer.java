package fr.loupe.library;

import fr.loupe.Db;
import fr.loupe.index.CorruptIndexException;
import fr.loupe.index.Document;
import fr.loupe.index.Index;
import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Porte dans l'index les changements de la base. Une tâche n'est retirée qu'une fois l'index écrit sur le disque : après un
 * arrêt, au pire, le même travail est refait, ce qui ne change rien. L'index peut toujours être reconstruit depuis la base.
 */
public final class Indexer implements AutoCloseable {
  private static final Logger LOG = LoggerFactory.getLogger(Indexer.class);
  private static final int BATCH = 200;
  private static final long BATCH_TEXT = 20_000_000;

  private record Task(long id, long version) {}

  private record State(UUID id, long generation) {}

  private final Db db;
  private final Index index;
  private final Semaphore signal = new Semaphore(0);
  private final Thread thread;
  private volatile boolean stopping;

  public Indexer(Db db, Path folder) throws IOException {
    this.db = db;
    index = open(folder);
    thread = Thread.ofPlatform().name("indexation").start(this::run);
  }

  public Index index() {
    return index;
  }

  public void wake() {
    signal.release();
  }

  private Index open(Path folder) throws IOException {
    var known = db.tx(tx -> tx.one("SELECT id, generation FROM index_state", r -> new State(r.getObject(1, UUID.class), r.getLong(2))));
    Index found = null;
    try {
      found = Index.open(folder);
    } catch (CorruptIndexException e) {
      LOG.warn("{} : l'index va être reconstruit", e.getMessage());
    }
    if (found != null && known.isPresent() && found.id().equals(known.get().id)) {
      // Un cran d'avance : arrêt juste avant de noter le lot dans la base, qui sera refait. En retard, ou plus en avance,
      // c'est que l'un des deux a été restauré depuis une sauvegarde.
      long ahead = found.generation() - known.get().generation;
      if (ahead == 0 || ahead == 1) return found;
    }
    var fresh = Index.create(folder);
    int count = db.tx(tx -> {
      tx.update("INSERT INTO index_state (id, generation) VALUES (?, ?) ON CONFLICT (one) DO UPDATE SET id = excluded.id, generation = excluded.generation", fresh.id(), fresh.generation());
      return tx.update("INSERT INTO index_task SELECT id, nextval('index_version') FROM document WHERE status = 'READY' ON CONFLICT DO NOTHING");
    });
    if (count > 0) LOG.info("Reconstruction de l'index : {} documents", count);
    return fresh;
  }

  private void run() {
    while (!stopping) {
      try {
        if (step()) continue;
        pause();
      } catch (Exception e) {
        if (stopping) return;
        LOG.error("Indexation, nouvel essai bientôt", e);
        pause();
      }
    }
  }

  private void pause() {
    try {
      signal.tryAcquire(5, TimeUnit.SECONDS);
      signal.drainPermits();
    } catch (InterruptedException e) {
      stopping = true;
    }
  }

  /** Traite un lot. Faux s'il n'y avait rien à faire. */
  private boolean step() throws IOException {
    var tasks = db.tx(tx -> tx.query("SELECT document_id, version FROM index_task ORDER BY version LIMIT " + BATCH, r -> new Task(r.getLong(1), r.getLong(2))));
    if (tasks.isEmpty()) return false;
    var done = new ArrayList<Task>();
    var upserts = new ArrayList<Document>();
    var removed = new ArrayList<Long>();
    long text = 0;
    for (var task : tasks) {
      if (text > BATCH_TEXT) break;
      var document = db.tx(tx -> tx.one("SELECT collection_id, type, day, title, body FROM document WHERE id = ? AND status = 'READY'", r -> {
        var day = r.getObject(3, LocalDate.class);
        return new Document(task.id, r.getLong(1), r.getInt(2), day == null ? Document.NO_DAY : (int) day.toEpochDay(), r.getString(4), r.getString(5));
      }, task.id));
      document.ifPresentOrElse(upserts::add, () -> removed.add(task.id));
      text += document.map(d -> d.body().length()).orElse(0);
      done.add(task);
    }
    index.apply(upserts, removed);
    db.tx(tx -> {
      // Un document modifié entre-temps a une autre version : sa tâche reste.
      for (var task : done) tx.update("DELETE FROM index_task WHERE document_id = ? AND version = ?", task.id, task.version);
      return tx.update("UPDATE index_state SET generation = ? WHERE id = ?", index.generation(), index.id());
    });
    return true;
  }

  @Override
  public void close() {
    // Sans interrompre le fil : il finit le lot en cours, puis s'arrête.
    stopping = true;
    signal.release();
    try {
      thread.join(20_000);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
