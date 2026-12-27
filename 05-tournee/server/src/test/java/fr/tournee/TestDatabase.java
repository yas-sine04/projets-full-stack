package fr.tournee;

import io.quarkus.test.common.QuarkusTestResourceLifecycleManager;
import java.net.URI;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Map;

/** Crée une base vide sur un vrai PostgreSQL pour la durée des tests, puis la supprime. */
public class TestDatabase implements QuarkusTestResourceLifecycleManager {
  private final String name = "tournee_test_" + ProcessHandle.current().pid();
  private String server;
  private String[] user;

  @Override
  public Map<String, String> start() {
    var url = System.getenv("TEST_DATABASE_URL");
    if (url == null) throw new IllegalStateException("Définissez TEST_DATABASE_URL, par exemple postgresql://postgres@localhost:5432/postgres");
    var uri = URI.create(url);
    user = (uri.getUserInfo() + ":").split(":", -1);
    server = "jdbc:postgresql://" + uri.getHost() + ":" + (uri.getPort() < 0 ? 5432 : uri.getPort()) + "/";
    execute("DROP DATABASE IF EXISTS " + name);
    execute("CREATE DATABASE " + name);
    // Un mot de passe vide serait ignoré par la configuration ; il est sans effet en authentification « trust ».
    return Map.of("quarkus.datasource.jdbc.url", server + name, "quarkus.datasource.username", user[0], "quarkus.datasource.password", user[1].isEmpty() ? "aucun" : user[1]);
  }

  @Override
  public void stop() {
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
