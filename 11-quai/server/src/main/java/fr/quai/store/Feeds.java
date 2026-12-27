package fr.quai.store;

import fr.quai.core.ApiException;
import fr.quai.core.Db;
import fr.quai.gtfs.GtfsReader;
import fr.quai.gtfs.GtfsReader.Warning;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.OptionalLong;

/** Les horaires importés. Un seul est en service. */
public class Feeds {
  private static final int KEPT = 10;

  public record Feed(long id, String name, long importedAt, LocalDate starts, LocalDate ends, int stops, int lines, int trips, List<Warning> warnings, boolean active) {}

  private final Db db;

  public Feeds(Db db) {
    this.db = db;
  }

  /** Lit et contrôle le fichier avant de l'enregistrer : un fichier inutilisable n'entre jamais dans la base. */
  public long add(Path path) {
    var result = GtfsReader.read(path);
    var t = result.timetable();
    try {
      byte[] bytes = Files.readAllBytes(path);
      return db.tx(tx -> {
        tx.query("SELECT pg_advisory_xact_lock(11)", r -> 0);
        if (tx.one("SELECT count(*) FROM feed", r -> r.getInt(1)).orElseThrow() >= KEPT) throw ApiException.invalid("Dix horaires sont déjà gardés. Supprimez-en un ancien d'abord.");
        return tx.one("INSERT INTO feed (name, starts, ends, stops, lines, trips, warnings, file) VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?) RETURNING id", r -> r.getLong(1),
            t.name, t.starts, t.ends, t.stations.length, t.lines.length, t.trips.length, Json.write(result.warnings()), bytes).orElseThrow();
      });
    } catch (IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }

  public List<Feed> all() {
    return db.tx(tx -> tx.query("SELECT id, name, extract(epoch FROM imported_at)::bigint, starts, ends, stops, lines, trips, warnings, active FROM feed ORDER BY id DESC",
        r -> new Feed(r.getLong(1), r.getString(2), r.getLong(3), r.getObject(4, LocalDate.class), r.getObject(5, LocalDate.class), r.getInt(6), r.getInt(7), r.getInt(8), List.of(Json.read(r.getString(9), Warning[].class)), r.getBoolean(10))));
  }

  public void activate(long id) {
    db.tx(tx -> {
      tx.query("SELECT pg_advisory_xact_lock(11)", r -> 0);
      tx.update("UPDATE feed SET active = false WHERE active AND id <> ?", id);
      if (tx.update("UPDATE feed SET active = true WHERE id = ?", id) == 0) throw ApiException.notFound();
      return null;
    });
  }

  public void delete(long id) {
    db.tx(tx -> {
      var active = tx.one("SELECT active FROM feed WHERE id = ? FOR UPDATE", r -> r.getBoolean(1), id).orElseThrow(ApiException::notFound);
      if (active) throw ApiException.invalid("Ces horaires sont en service. Mettez-en d'autres en service d'abord.");
      return tx.update("DELETE FROM feed WHERE id = ?", id);
    });
  }

  public OptionalLong active() {
    return db.tx(tx -> tx.query("SELECT id FROM feed WHERE active", r -> r.getLong(1))).stream().mapToLong(Long::longValue).findFirst();
  }

  public byte[] file(long id) {
    return db.tx(tx -> tx.one("SELECT file FROM feed WHERE id = ?", r -> r.getBytes(1), id)).orElseThrow(ApiException::notFound);
  }
}
