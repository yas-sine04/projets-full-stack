package fr.enclume.runner;

import java.io.IOException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Envoie le journal par morceaux, dans l'ordre, chacun avec sa position. Un envoi dont la réponse s'est perdue est
 * répété et le serveur l'ignore. Sans rien à envoyer, il signale quand même que l'exécuteur est en vie.
 */
final class LogSender {
  /** Un peu sous la limite du serveur. */
  static final int MAX = 1_900_000;
  private static final int CHUNK = 200_000;
  private static final long QUIET = TimeUnit.SECONDS.toNanos(10);
  private final Server server;
  private final Job job;
  private final Runnable onLost;
  private final ReentrantLock lock = new ReentrantLock();
  private final Condition changed = lock.newCondition();
  private final StringBuilder waiting = new StringBuilder();
  private final Thread thread;
  private int accepted;
  private int sent;
  private boolean truncated;
  private boolean closed;
  private volatile boolean lost;

  LogSender(Server server, Job job, Runnable onLost) {
    this.server = server;
    this.job = job;
    this.onLost = onLost;
    this.thread = Thread.startVirtualThread(this::run);
  }

  void write(String text) {
    lock.lock();
    try {
      if (truncated) return;
      if (accepted + text.length() > MAX) {
        truncated = true;
        text = text.substring(0, Math.max(0, MAX - accepted)) + "\n[journal tronqué : trop long]\n";
      }
      accepted += text.length();
      waiting.append(text);
      changed.signal();
    } finally {
      lock.unlock();
    }
  }

  boolean lost() {
    return lost;
  }

  /** Envoie ce qui reste, puis s'arrête. */
  void close() throws InterruptedException {
    lock.lock();
    try {
      closed = true;
      changed.signal();
    } finally {
      lock.unlock();
    }
    thread.join(TimeUnit.SECONDS.toMillis(60));
    thread.interrupt();
  }

  private void run() {
    try {
      long pause = 500;
      while (true) {
        String text;
        lock.lock();
        try {
          for (long left = QUIET; waiting.isEmpty() && !closed && left > 0; ) left = changed.awaitNanos(left);
          if (waiting.isEmpty() && closed) return;
          int length = Math.min(CHUNK, waiting.length());
          // Ne coupe pas un caractère codé sur deux unités.
          if (length > 0 && Character.isHighSurrogate(waiting.charAt(length - 1)) && (length < waiting.length() || !closed)) length--;
          text = waiting.substring(0, length);
        } finally {
          lock.unlock();
        }
        try {
          // La taille annoncée fait foi : si une réponse s'est perdue, le renvoi a pu grossir entre-temps, et le serveur
          // n'en a gardé que la première version.
          int known = server.log(job, sent, text);
          int stored = Math.clamp(known - sent, 0, text.length());
          sent += stored;
          lock.lock();
          try {
            waiting.delete(0, stored);
          } finally {
            lock.unlock();
          }
          pause = 500;
        } catch (Server.LostJob e) {
          lost = true;
          onLost.run();
          return;
        } catch (IOException e) {
          pause = Math.min(8_000, pause * 2);
        }
        // Regroupe les petites écritures.
        if (!closed || pause > 500) Thread.sleep(pause);
      }
    } catch (InterruptedException e) {
      // Arrêt demandé.
    }
  }
}
