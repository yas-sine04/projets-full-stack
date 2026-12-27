package fr.tournee.plan;

import fr.tournee.ApiException;
import fr.tournee.Db;
import fr.tournee.solver.Solution;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import tools.jackson.databind.ObjectMapper;

/** Lecture et écriture des journées. Toute requête porte sur le compte : celle d'un autre est « introuvable ». */
@ApplicationScoped
public class Plans {
  static final int MAX_PER_ACCOUNT = 200;

  public record Summary(long id, String name, LocalDate date, int stops, int vehicles, Integer unassigned, Long meters) {}

  private static final String COLUMNS = "id, version, content, solution";
  private final Db db;
  private final ObjectMapper json;

  Plans(Db db, ObjectMapper json) {
    this.db = db;
    this.json = json;
  }

  List<Summary> list(long account) {
    return db.query("""
        SELECT id, content->>'name', (content->>'date')::date, jsonb_array_length(content->'stops'), jsonb_array_length(content->'vehicles'),
               jsonb_array_length(solution->'unassigned'), (solution->>'meters')::bigint
        FROM plan WHERE account_id = ? ORDER BY (content->>'date')::date DESC, id DESC""",
        r -> new Summary(r.getLong(1), r.getString(2), r.getObject(3, LocalDate.class), r.getInt(4), r.getInt(5), r.getObject(6, Integer.class), r.getObject(7, Long.class)),
        account);
  }

  Plan get(long account, long id) {
    return db.query("SELECT " + COLUMNS + " FROM plan WHERE id = ? AND account_id = ?", this::read, id, account).stream().findFirst().orElseThrow(Plans::notFound);
  }

  public Plan create(long account, PlanContent content) {
    var created = db.query("INSERT INTO plan (account_id, content) SELECT ?, ?::jsonb WHERE (SELECT count(*) FROM plan WHERE account_id = ?) < ? RETURNING " + COLUMNS,
        this::read, account, json.writeValueAsString(content), account, MAX_PER_ACCOUNT);
    if (created.isEmpty()) throw new ApiException(409, "TOO_MANY_PLANS", "Supprimez d'anciennes journées avant d'en créer une nouvelle.");
    return created.getFirst();
  }

  /** Remplace le contenu si personne ne l'a modifié depuis la version donnée. */
  Plan replace(long account, long id, long version, PlanContent content) {
    var before = get(account, id);
    // Changer le nom ou la date ne remet pas les tournées en cause.
    boolean keep = before.content().toProblem().equals(content.toProblem());
    return db.query("UPDATE plan SET content = ?::jsonb, version = version + 1, updated_at = now(), solution = CASE WHEN ? THEN solution END WHERE id = ? AND account_id = ? AND version = ? RETURNING " + COLUMNS,
            this::read, json.writeValueAsString(content), keep, id, account, version).stream().findFirst()
        .orElseThrow(() -> new ApiException(409, "VERSION_CONFLICT", "Cette journée a été modifiée ailleurs. Rechargez-la avant de recommencer."));
  }

  void delete(long account, long id) {
    if (db.update("DELETE FROM plan WHERE id = ? AND account_id = ?", id, account) == 0) throw notFound();
  }

  /** Enregistre un résultat, sauf si les données ont changé pendant le calcul. */
  boolean saveSolution(Plan plan, Solution solution) {
    return db.update("UPDATE plan SET solution = ?::jsonb WHERE id = ? AND version = ?", json.writeValueAsString(solution), plan.id(), plan.version()) == 1;
  }

  private Plan read(ResultSet row) throws SQLException {
    var solution = row.getString(4);
    return new Plan(row.getLong(1), row.getLong(2), json.readValue(row.getString(3), PlanContent.class),
        solution == null ? null : json.readValue(solution, Solution.class));
  }

  private static ApiException notFound() {
    return new ApiException(404, "NOT_FOUND", "Journée introuvable.");
  }
}
