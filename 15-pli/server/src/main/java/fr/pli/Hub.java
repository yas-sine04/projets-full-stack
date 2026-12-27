package fr.pli;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Prévient les sessions ouvertes, IMAP et webmail, que leur boîte a changé, même depuis un autre serveur. */
public final class Hub {
  private final ConcurrentHashMap<Long, Set<Runnable>> watching = new ConcurrentHashMap<>();
  private final Runnable outbox;
  /** outbox : à réveiller quand un envoi est en file. */
  public Hub(Runnable outbox) { this.outbox = outbox; }

  /** action doit être brève. Fermer pour ne plus être prévenu. */
  public AutoCloseable watch(long account, Runnable action) {
    watching.compute(account, (k, s) -> { if (s == null) s = ConcurrentHashMap.newKeySet(); s.add(action); return s; });
    return () -> watching.computeIfPresent(account, (k, s) -> { s.remove(action); return s.isEmpty() ? null : s; });
  }
  void heard(String what) {
    if (what.isEmpty()) { watching.values().forEach(s -> s.forEach(Runnable::run)); outbox.run(); }
    else if (what.equals("outbox")) outbox.run();
    else watching.getOrDefault(Long.parseLong(what), Set.of()).forEach(Runnable::run);
  }
}
