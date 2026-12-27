package fr.tournee;

import jakarta.enterprise.context.ApplicationScoped;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;

/** Le peu de JDBC dont l'application a besoin. Chaque appel est une instruction SQL autonome. */
@ApplicationScoped
public class Db {
  public interface Reader<T> {
    T read(ResultSet row) throws SQLException;
  }

  private final DataSource source;

  Db(DataSource source) {
    this.source = source;
  }

  public <T> List<T> query(String sql, Reader<T> reader, Object... params) {
    try (var connection = source.getConnection(); var statement = connection.prepareStatement(sql)) {
      bind(statement, params);
      try (var rows = statement.executeQuery()) {
        var out = new ArrayList<T>();
        while (rows.next()) out.add(reader.read(rows));
        return out;
      }
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  /** Nombre de lignes modifiées. */
  public int update(String sql, Object... params) {
    try (var connection = source.getConnection(); var statement = connection.prepareStatement(sql)) {
      bind(statement, params);
      return statement.executeUpdate();
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  private static void bind(PreparedStatement statement, Object[] params) throws SQLException {
    for (int i = 0; i < params.length; i++) statement.setObject(i + 1, params[i]);
  }
}
