package fr.quai.store;

import fr.quai.core.ApiException;
import fr.quai.core.Db;
import java.time.LocalDate;
import java.util.List;

/** Perturbations déclarées par les agents. */
public class Disruptions {
  public enum Kind { CANCEL, DELAY, CLOSE, INFO }

  /** starts et ends : secondes Unix. fromStop : quai à partir duquel la course est en retard ; null : dès le départ. */
  public record Disruption(long id, Kind kind, String trip, LocalDate day, Integer minutes, String fromStop, String station, String line, Long starts, Long ends, String message) {}

  private static final String COLUMNS = "id, kind, trip, day, minutes, from_stop, station, line, extract(epoch FROM starts)::bigint, extract(epoch FROM ends)::bigint, message";
  private final Db db;

  public Disruptions(Db db) {
    this.db = db;
  }

  /** Celles en cours ou à venir, plus celles de la veille : une course de nuit peut encore rouler. */
  public List<Disruption> current() {
    return db.tx(tx -> tx.query("SELECT " + COLUMNS + " FROM disruption WHERE day >= current_date - 2 OR ends > now() ORDER BY id", r -> new Disruption(r.getLong(1), Kind.valueOf(r.getString(2)), r.getString(3), r.getObject(4, LocalDate.class),
        r.getObject(5, Integer.class), r.getString(6), r.getString(7), r.getString(8), r.getObject(9, Long.class), r.getObject(10, Long.class), r.getString(11))));
  }

  /** Une course n'a qu'un état par jour : la nouvelle déclaration remplace la précédente. */
  public void add(Disruption d) {
    db.tx(tx -> tx.update("""
        INSERT INTO disruption (kind, trip, day, minutes, from_stop, station, line, starts, ends, message)
        VALUES (?, ?, ?::date, ?::int, ?, ?, ?, to_timestamp(?::bigint), to_timestamp(?::bigint), ?)
        ON CONFLICT (trip, day) DO UPDATE SET kind = EXCLUDED.kind, minutes = EXCLUDED.minutes, from_stop = EXCLUDED.from_stop, message = EXCLUDED.message, created_at = now()""",
        d.kind().name(), d.trip(), d.day(), d.minutes(), d.fromStop(), d.station(), d.line(), d.starts(), d.ends(), d.message()));
  }

  public void delete(long id) {
    if (db.tx(tx -> tx.update("DELETE FROM disruption WHERE id = ?", id)) == 0) throw ApiException.notFound();
  }
}
