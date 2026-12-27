package fr.tournee.plan;

import fr.tournee.plan.Progress.State;
import fr.tournee.solver.Solution;
import io.smallrye.mutiny.Multi;
import io.smallrye.mutiny.subscription.MultiEmitter;
import java.util.HashSet;
import java.util.Set;

/** Un calcul et les navigateurs qui le suivent. */
final class Job {
  private static final long PUBLISH_EVERY_NANOS = 200_000_000;

  final long account;
  final Plan plan;
  final long limitMillis;
  private final Set<MultiEmitter<? super Progress>> followers = new HashSet<>();
  private volatile boolean stopped;
  private Progress latest;
  private long lastPublished;
  private long startedAt;

  Job(long account, Plan plan, long limitMillis) {
    this.account = account;
    this.plan = plan;
    this.limitMillis = limitMillis;
    this.latest = new Progress(State.WAITING, 0, limitMillis, 0, null);
  }

  void stop() {
    stopped = true;
  }

  boolean isStopped() {
    return stopped;
  }

  void started() {
    startedAt = System.nanoTime();
  }

  /** Suit le calcul : l'état actuel tout de suite, puis chaque changement jusqu'à la fin. */
  Multi<Progress> follow() {
    return Multi.createFrom().emitter(emitter -> {
      synchronized (this) {
        emitter.emit(latest);
        if (latest.state().isFinal()) {
          emitter.complete();
          return;
        }
        followers.add(emitter);
      }
      emitter.onTermination(() -> {
        synchronized (this) {
          followers.remove(emitter);
        }
      });
    });
  }

  /** Retient chaque progrès, mais n'en envoie pas plus de cinq par seconde. L'état final part toujours. */
  synchronized void update(State state, long iterations, Solution solution) {
    long now = System.nanoTime();
    latest = new Progress(state, startedAt == 0 ? 0 : (now - startedAt) / 1_000_000, limitMillis, iterations, solution);
    if (!state.isFinal() && now - lastPublished < PUBLISH_EVERY_NANOS) return;
    lastPublished = now;
    // Copie : terminer un abonné le retire de la liste.
    for (var follower : Set.copyOf(followers)) {
      follower.emit(latest);
      if (state.isFinal()) follower.complete();
    }
  }
}
