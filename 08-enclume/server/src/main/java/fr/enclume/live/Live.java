package fr.enclume.live;

import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Prévient les pages ouvertes que quelque chose a changé. Seul le nom du sujet est envoyé : la page relit ensuite ce
 * qu'elle affiche, avec les contrôles d'accès habituels. Un message perdu n'a donc pas de conséquence durable.
 */
@Component
public class Live {
  private static final int PING_SECONDS = 15;
  private final Map<Long, Set<Subscriber>> rooms = new ConcurrentHashMap<>();
  private volatile boolean closed;

  /** À appeler même au milieu d'une transaction : l'annonce attend qu'elle soit validée. */
  public void publish(long repoId, String topic) {
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
        @Override
        public void afterCommit() {
          send(repoId, topic);
        }
      });
    } else send(repoId, topic);
  }

  private void send(long repoId, String topic) {
    rooms.getOrDefault(repoId, Set.of()).forEach(s -> s.add(topic));
  }

  /** allowed est revérifié régulièrement : perdre l'accès au dépôt coupe le flux. */
  public SseEmitter subscribe(long repoId, BooleanSupplier allowed) {
    var subscriber = new Subscriber();
    rooms.compute(repoId, (id, room) -> {
      var next = room == null ? ConcurrentHashMap.<Subscriber>newKeySet() : room;
      next.add(subscriber);
      return next;
    });
    subscriber.emitter.onCompletion(subscriber::close);
    subscriber.emitter.onError(e -> subscriber.close());
    Thread.startVirtualThread(() -> {
      try {
        subscriber.run(allowed);
      } finally {
        rooms.computeIfPresent(repoId, (id, room) -> {
          room.remove(subscriber);
          return room.isEmpty() ? null : room;
        });
      }
    });
    return subscriber.emitter;
  }

  @EventListener(ContextClosedEvent.class)
  void shutdown() {
    closed = true;
    rooms.values().forEach(room -> room.forEach(Subscriber::close));
  }

  private final class Subscriber {
    private final SseEmitter emitter = new SseEmitter(0L);
    private final ReentrantLock lock = new ReentrantLock();
    private final Condition changed = lock.newCondition();
    /** Un sujet répété avant d'être envoyé ne l'est qu'une fois : une page lente ne fait pas grossir la mémoire. */
    private Set<String> topics = new LinkedHashSet<>();
    private boolean done;

    void add(String topic) {
      lock.lock();
      try {
        topics.add(topic);
        changed.signal();
      } finally {
        lock.unlock();
      }
    }

    void close() {
      lock.lock();
      try {
        done = true;
        changed.signal();
      } finally {
        lock.unlock();
      }
    }

    private Set<String> next() throws InterruptedException {
      lock.lock();
      try {
        long left = TimeUnit.SECONDS.toNanos(PING_SECONDS);
        while (topics.isEmpty() && !done && left > 0) left = changed.awaitNanos(left);
        var taken = topics;
        topics = new LinkedHashSet<>();
        return done ? null : taken;
      } finally {
        lock.unlock();
      }
    }

    void run(BooleanSupplier allowed) {
      try {
        emitter.send(SseEmitter.event().comment("bonjour"));
        Set<String> taken;
        while (!closed && (taken = next()) != null) {
          if (taken.isEmpty()) {
            if (!allowed.getAsBoolean()) break;
            emitter.send(SseEmitter.event().comment("ping"));
          } else emitter.send(SseEmitter.event().data(String.join(" ", taken)));
        }
        emitter.complete();
      } catch (IOException | IllegalStateException e) {
        // La page est partie.
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }
  }
}
