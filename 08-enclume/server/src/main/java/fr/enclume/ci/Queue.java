package fr.enclume.ci;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Réveille les exécuteurs en attente quand un travail devient disponible. */
@Component
class Queue {
  private final ReentrantLock lock = new ReentrantLock();
  private final Condition arrived = lock.newCondition();
  private long generation;
  private boolean closed;

  void wakeAfterCommit() {
    if (!TransactionSynchronizationManager.isSynchronizationActive()) {
      wake();
      return;
    }
    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
      @Override
      public void afterCommit() {
        wake();
      }
    });
  }

  private void wake() {
    lock.lock();
    try {
      generation++;
      arrived.signalAll();
    } finally {
      lock.unlock();
    }
  }

  /** À lire avant de chercher un travail : ce qui arrive ensuite interrompra l'attente. */
  long generation() {
    lock.lock();
    try {
      return generation;
    } finally {
      lock.unlock();
    }
  }

  /** Renvoie false quand il ne sert plus à rien d'attendre. */
  boolean awaitChange(long seen, long nanos) {
    lock.lock();
    try {
      while (generation == seen && nanos > 0 && !closed) nanos = arrived.awaitNanos(nanos);
      return generation != seen && !closed;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return false;
    } finally {
      lock.unlock();
    }
  }

  @EventListener(ContextClosedEvent.class)
  void close() {
    closed = true;
    wake();
  }

  static final long WAIT = TimeUnit.SECONDS.toNanos(20);
}
