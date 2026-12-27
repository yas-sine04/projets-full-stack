package fr.pli;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.flywaydb.core.Flyway;
import org.postgresql.PGConnection;
import org.slf4j.LoggerFactory;

/** Le strict nécessaire au-dessus de JDBC. */
public final class Db implements AutoCloseable {
  public interface Read<T> { T row(ResultSet r) throws SQLException; }
  public interface Work<T> { T run(Tx tx) throws SQLException; }
  public static final class Failure extends RuntimeException {
    private static final long serialVersionUID = 1;
    Failure(SQLException e) { super(e.getMessage(), e); }
  }

  private final HikariDataSource pool;
  private final String url, user, password;
  private volatile boolean closed;

  public Db(String url, String user, String password) {
    this.url = url;
    this.user = user;
    this.password = password;
    var c = new HikariConfig();
    c.setJdbcUrl(url);
    c.setUsername(user);
    c.setPassword(password);
    c.setMaximumPoolSize(20);
    c.setAutoCommit(false);
    // Au démarrage de Docker, la base peut arriver après nous.
    c.setInitializationFailTimeout(30_000);
    pool = new HikariDataSource(c);
    Flyway.configure().dataSource(pool).load().migrate();
  }

  public <T> T tx(Work<T> work) {
    try (var c = pool.getConnection()) {
      try {
        var out = work.run(new Tx(c));
        c.commit();
        return out;
      } catch (SQLException | RuntimeException | Error e) {
        c.rollback();
        throw e;
      }
    } catch (SQLException e) {
      throw new Failure(e);
    }
  }
  public <T> List<T> list(String sql, Read<T> read, Object... args) { return tx(t -> t.list(sql, read, args)); }
  public <T> T one(String sql, Read<T> read, Object... args) { return tx(t -> t.one(sql, read, args)); }
  public int run(String sql, Object... args) { return tx(t -> t.run(sql, args)); }

  public static final class Tx {
    private final Connection c;
    Tx(Connection c) { this.c = c; }

    private PreparedStatement prepare(String sql, Object... args) throws SQLException {
      var s = c.prepareStatement(sql);
      try {
        for (int i = 0; i < args.length; i++) switch (args[i]) {
          case Instant t -> s.setObject(i + 1, t.atOffset(java.time.ZoneOffset.UTC));
          case String[] a -> s.setArray(i + 1, c.createArrayOf("text", a));
          case Long[] a -> s.setArray(i + 1, c.createArrayOf("bigint", a));
          case null, default -> s.setObject(i + 1, args[i]);
        }
        return s;
      } catch (SQLException | RuntimeException e) {
        s.close();
        throw e;
      }
    }
    public <T> List<T> list(String sql, Read<T> read, Object... args) throws SQLException {
      try (var s = prepare(sql, args); var r = s.executeQuery()) {
        var out = new ArrayList<T>();
        while (r.next()) out.add(read.row(r));
        return out;
      }
    }
    /** La première ligne, ou null. */
    public <T> T one(String sql, Read<T> read, Object... args) throws SQLException {
      try (var s = prepare(sql, args); var r = s.executeQuery()) { return r.next() ? read.row(r) : null; }
    }
    /** Ligne par ligne, sans tout garder en mémoire. */
    public void each(String sql, Read<?> read, Object... args) throws SQLException {
      try (var s = prepare(sql, args)) {
        s.setFetchSize(500);
        try (var r = s.executeQuery()) { while (r.next()) read.row(r); }
      }
    }
    public int run(String sql, Object... args) throws SQLException { try (var s = prepare(sql, args)) { return s.executeUpdate(); } }
    public long id(String sql, Object... args) throws SQLException { return one(sql, r -> r.getLong(1), args); }
  }

  public static Instant instant(ResultSet r, String column) throws SQLException { var t = r.getObject(column, java.time.OffsetDateTime.class); return t == null ? null : t.toInstant(); }
  public static List<String> strings(ResultSet r, String column) throws SQLException { return List.of((String[]) r.getArray(column).getArray()); }

  /** Écoute les annonces des autres serveurs (et les nôtres). Après une coupure, "" prévient qu'on a pu en manquer. */
  public void listen(String channel, Consumer<String> heard) {
    Thread.ofPlatform().daemon().name("annonces").start(() -> {
      boolean first = true;
      while (!closed) {
        try (var c = java.sql.DriverManager.getConnection(url, user, password); var s = c.createStatement()) {
          s.execute("LISTEN " + channel);
          if (!first) heard.accept("");
          first = false;
          var pg = c.unwrap(PGConnection.class);
          while (!closed) { var all = pg.getNotifications(1000); if (all != null) for (var n : all) heard.accept(n.getParameter()); }
        } catch (SQLException e) {
          if (closed) return;
          LoggerFactory.getLogger(Db.class).warn("Annonces interrompues, nouvel essai : {}", e.getMessage());
          try { Thread.sleep(1000); } catch (InterruptedException x) { return; }
        }
      }
    });
  }
  @Override public void close() { closed = true; pool.close(); }
}
