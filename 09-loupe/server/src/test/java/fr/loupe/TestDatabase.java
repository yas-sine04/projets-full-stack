package fr.loupe;

import java.net.URI;
import java.sql.DriverManager;
import java.sql.SQLException;

/** Base vide sur un vrai PostgreSQL, supprimée à la fermeture. */
final class TestDatabase implements AutoCloseable {
  private final String name = "loupe_test_" + ProcessHandle.current().pid();
  private final String server;
  final String[] user;

  TestDatabase() {
    var url = System.getenv("TEST_DATABASE_URL");
    if (url == null) throw new IllegalStateException("Définissez TEST_DATABASE_URL, par exemple postgresql://postgres@localhost:5432/postgres");
    var uri = URI.create(url);
    user = (uri.getUserInfo() + ":").split(":", -1);
    server = "jdbc:postgresql://" + uri.getHost() + ":" + (uri.getPort() < 0 ? 5432 : uri.getPort()) + "/";
    execute("DROP DATABASE IF EXISTS " + name);
    execute("CREATE DATABASE " + name);
  }

  String url() {
    return server + name;
  }

  Config config(java.nio.file.Path data, int attempts) {
    return new Config(0, url(), user[0], user[1], data, 2, 5, 1_000, attempts, false, false);
  }

  @Override
  public void close() {
    execute("DROP DATABASE IF EXISTS " + name + " WITH (FORCE)");
  }

  private void execute(String sql) {
    try (var connection = DriverManager.getConnection(server + "postgres", user[0], user[1]); var statement = connection.createStatement()) {
      statement.execute(sql);
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }
}
