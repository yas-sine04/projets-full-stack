package fr.sesame.account;

import fr.sesame.Core;
import fr.sesame.web.Problem;
import java.time.Duration;
import java.time.Instant;

/** Freine les essais. En base, donc commun à tous les serveurs. */
public final class Throttle {
  static final Duration WINDOW = Duration.ofMinutes(15);

  private Throttle() {}

  /** Compte l'essai avant de le juger : des essais simultanés ne passent pas entre les mailles. */
  public static void attempt(Core core, String key, int limit) {
    Instant now = core.now();
    boolean refused = core.db().inTransaction(h -> {
      h.createUpdate("SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))").bind("key", key).execute();
      int count = h.createQuery("SELECT count(*) FROM failures WHERE key = :key AND at > :since").bind("key", key).bind("since", now.minus(WINDOW)).mapTo(int.class).one();
      if (count >= limit) return true;
      h.createUpdate("INSERT INTO failures (key, at) VALUES (:key, :at)").bind("key", key).bind("at", now).execute();
      return false;
    });
    if (refused) throw new Problem(429, "TOO_MANY", "Trop d'essais. Attendez un quart d'heure, ou connectez-vous avec une clé d'accès.");
  }

  public static void succeeded(Core core, String key) {
    core.db().useHandle(h -> h.createUpdate("DELETE FROM failures WHERE key = :key").bind("key", key).execute());
  }

  /** Retire un seul essai : réussir avec son propre compte ne doit pas effacer ceux faits contre les autres. */
  static void forgive(Core core, String key) {
    core.db().useHandle(h -> h.createUpdate("DELETE FROM failures WHERE ctid = (SELECT ctid FROM failures WHERE key = :key ORDER BY at DESC LIMIT 1)").bind("key", key).execute());
  }
}
