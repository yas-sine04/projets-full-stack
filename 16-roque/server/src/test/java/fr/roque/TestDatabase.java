package fr.roque;

import java.net.URI;
import java.sql.DriverManager;
import java.sql.SQLException;

/** Base vide sur un vrai PostgreSQL, supprimée à la fermeture. */
final class TestDatabase implements AutoCloseable {
  private static final java.util.concurrent.atomic.AtomicInteger COUNT = new java.util.concurrent.atomic.AtomicInteger();
  private final String name = "roque_test_" + ProcessHandle.current().pid() + "_" + COUNT.incrementAndGet();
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

  @Override
  public void close() {
    execute("DROP DATABASE IF EXISTS " + name + " WITH (FORCE)");
  }

  void execute(String sql) {
    try (var connection = DriverManager.getConnection(server + "postgres", user[0], user[1]); var statement = connection.createStatement()) {
      statement.execute(sql);
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }
}
