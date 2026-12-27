package fr.loupe.library;

import fr.loupe.Db;
import fr.loupe.extract.Extract;
import fr.loupe.extract.Extractor;
import fr.loupe.extract.UnreadableException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Lit les fichiers déposés, en arrière-plan. La liste d'attente est dans la base : un arrêt n'en perd aucun. */
public final class Extraction implements AutoCloseable {
  private static final Logger LOG = LoggerFactory.getLogger(Extraction.class);
  private static final int MAX_ATTEMPTS = 3;

  private final Db db;
  private final Extractor extractor;
  private final Runnable done;
  private final Semaphore signal = new Semaphore(0);
  private final ConcurrentHashMap<Long, Boolean> busy = new ConcurrentHashMap<>();
  private final List<Thread> threads = new ArrayList<>();
  private volatile Documents documents;

  public Extraction(Db db, Extractor extractor, Runnable done) {
    this.db = db;
    this.extractor = extractor;
    this.done = done;
  }

  public void start(Documents from, int count) {
    documents = from;
    for (int i = 0; i < count; i++) threads.add(Thread.ofVirtual().name("lecture-" + i).start(this::run));
  }

  public void wake() {
    signal.release();
  }

  private void run() {
    while (!Thread.currentThread().isInterrupted()) {
      try {
        var id = claim();
        if (id.isPresent()) {
          try {
            process(id.get());
          } finally {
            busy.remove(id.get());
          }
        } else {
          signal.tryAcquire(10, TimeUnit.SECONDS);
          signal.drainPermits();
        }
      } catch (InterruptedException e) {
        return;
      } catch (Exception e) {
        if (Thread.currentThread().isInterrupted()) return;
        LOG.error("Lecture d'un document", e);
        try {
          Thread.sleep(2_000);
        } catch (InterruptedException stop) {
          return;
        }
      }
    }
  }

  /** Compte l'essai avant de lire : un fichier qui ferait tomber le serveur ne sera pas relu à chaque démarrage. */
  private synchronized Optional<Long> claim() {
    return db.tx(tx -> {
      for (long id : tx.query("SELECT id FROM document WHERE status = 'PENDING' ORDER BY id LIMIT 20", r -> r.getLong(1))) {
        if (busy.containsKey(id)) continue;
        busy.put(id, true);
        if (tx.update("UPDATE document SET attempts = attempts + 1 WHERE id = ? AND attempts < ?", id, MAX_ATTEMPTS) == 1) {
          signal.release(); // un autre lecteur peut chercher la suite
          return Optional.of(id);
        }
        fail(tx, id, "La lecture de ce fichier a échoué plusieurs fois.");
        busy.remove(id);
      }
      return Optional.empty();
    });
  }

  private void process(long id) throws Exception {
    Extract found;
    try {
      found = extractor.read(documents.file(id));
    } catch (UnreadableException e) {
      db.tx(tx -> {
        fail(tx, id, e.getMessage());
        return null;
      });
      done.run();
      return;
    }
    // Le titre du fichier ne remplace celui tiré de son nom que s'il ressemble à un titre.
    var title = found.title() != null && found.title().length() <= 300 && !found.title().matches("(?i)microsoft word.*|untitled.*|sans titre.*|.*\\.(docx?|pdf|indd|odt|pptx?)") ? found.title() : null;
    db.tx(tx -> tx.update("UPDATE document SET status = 'READY', type = ?, title = coalesce(?, title), day = coalesce(day, ?), pages = ?, note = ?, body = ? WHERE id = ? AND status = 'PENDING'",
        found.type().ordinal(), title, found.day(), found.pages().size(), found.note(), String.join("\f", found.pages()), id));
    done.run();
  }

  private static void fail(Db.Tx tx, long id, String note) throws java.sql.SQLException {
    tx.update("UPDATE document SET status = 'FAILED', note = ? WHERE id = ? AND status = 'PENDING'", note, id);
  }

  @Override
  public void close() {
    threads.forEach(Thread::interrupt);
    for (var t : threads) {
      try {
        t.join(5_000);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }
  }
}
