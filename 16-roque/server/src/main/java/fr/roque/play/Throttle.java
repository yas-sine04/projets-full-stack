package fr.roque.play;

import java.time.Clock;
import java.util.ArrayDeque;
import java.util.concurrent.ConcurrentHashMap;

/** Pas plus de tant d'échecs par période, pour une même origine. */
public final class Throttle {
  private final int limit;
  private final long millis;
  private final Clock clock;
  private final ConcurrentHashMap<String, ArrayDeque<Long>> failures = new ConcurrentHashMap<>();
  public Throttle(int limit, long millis, Clock clock) { this.limit = limit; this.millis = millis; this.clock = clock; }

  public boolean blocked(String key) {
    var q = failures.get(key);
    if (q == null) return false;
    synchronized (q) { forget(q); return q.size() >= limit; }
  }
  public void failed(String key) {
    if (failures.size() > 50_000) failures.values().removeIf(q -> { synchronized (q) { forget(q); return q.isEmpty(); } });
    var q = failures.computeIfAbsent(key, k -> new ArrayDeque<>());
    synchronized (q) { q.add(clock.millis()); if (q.size() > limit) q.poll(); }
  }
  public void forgive(String key) { failures.remove(key); }
  private void forget(ArrayDeque<Long> q) { while (!q.isEmpty() && q.peek() < clock.millis() - millis) q.poll(); }
}
