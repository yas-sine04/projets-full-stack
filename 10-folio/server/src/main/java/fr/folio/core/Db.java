package fr.folio.core;

import jakarta.inject.Singleton;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;

/** Accès à PostgreSQL. */
@Singleton
public class Db {
  public interface Mapper<T> {
    T map(ResultSet row) throws SQLException;
  }

  public interface Work<T> {
    T run(Tx tx) throws SQLException;
  }

  private final DataSource source;

  public Db(DataSource source) {
    this.source = source;
  }

  /** Exécute le travail dans une transaction, annulée si une exception en sort. */
  public <T> T tx(Work<T> work) {
    try (var connection = source.getConnection()) {
      try {
        var result = work.run(new Tx(connection));
        connection.commit();
        return result;
      } catch (Throwable e) {
        connection.rollback();
        throw e;
      }
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  public static final class Tx {
    private final Connection connection;

    private Tx(Connection connection) {
      this.connection = connection;
    }

    public <T> List<T> query(String sql, Mapper<T> mapper, Object... params) throws SQLException {
      try (var statement = prepare(sql, params); var rows = statement.executeQuery()) {
        var list = new ArrayList<T>();
        while (rows.next()) list.add(mapper.map(rows));
        return list;
      }
    }

    public <T> Optional<T> one(String sql, Mapper<T> mapper, Object... params) throws SQLException {
      return query(sql, mapper, params).stream().findFirst();
    }

    public int update(String sql, Object... params) throws SQLException {
      try (var statement = prepare(sql, params)) {
        return statement.executeUpdate();
      }
    }

    private PreparedStatement prepare(String sql, Object... params) throws SQLException {
      var statement = connection.prepareStatement(sql);
      for (int i = 0; i < params.length; i++) statement.setObject(i + 1, params[i]);
      return statement;
    }
  }
}
