package fr.sesame;

import fr.sesame.account.Sessions;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Efface ce qui a expiré. Sans danger si plusieurs serveurs le font ensemble. */
public final class Housekeeping {
  private static final Logger LOG = LoggerFactory.getLogger(Housekeeping.class);
  private final Core core;

  public Housekeeping(Core core) { this.core = core; }

  void runQuietly() {
    try {
      run();
    } catch (RuntimeException e) {
      LOG.warn("Entretien : {}", e.toString());
    }
  }

  public void run() {
    core.keys().ensure();
    Instant now = core.now();
    core.db().useTransaction(h -> {
      // Une session oubliée se termine comme les autres : les applications en sont prévenues.
      var over = h.createQuery("SELECT id FROM sessions WHERE seen_at < :idle OR created_at < :old FOR UPDATE SKIP LOCKED").bind("idle", now.minus(Sessions.IDLE)).bind("old", now.minus(Sessions.MAXIMUM)).mapTo(UUID.class).list();
      Sessions.end(h, now, over);
    });
    core.db().useHandle(h -> {
      for (String table : new String[] {"tickets", "requests", "devices", "refresh_tokens", "codes"}) h.createUpdate("DELETE FROM " + table + " WHERE expires_at < :t").bind("t", now.minus(Duration.ofHours(1))).execute();
      h.createUpdate("DELETE FROM failures WHERE at < :t").bind("t", now.minus(Duration.ofHours(1))).execute();
      h.createUpdate("DELETE FROM events WHERE at < :t").bind("t", now.minus(Duration.ofDays(365))).execute();
      h.createUpdate("""
        DELETE FROM grants g WHERE created_at < :t AND NOT EXISTS (SELECT 1 FROM codes c WHERE c.grant_id = g.id)
          AND CASE WHEN 'offline_access' = ANY(scopes) THEN NOT EXISTS (SELECT 1 FROM refresh_tokens r WHERE r.grant_id = g.id)
              ELSE EXISTS (SELECT 1 FROM grants n WHERE n.session_id = g.session_id AND n.client_id = g.client_id AND n.created_at > g.created_at) END""").bind("t", now.minus(Duration.ofDays(1))).execute();
    });
  }
}
