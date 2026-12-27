package fr.enclume;

import java.net.URI;
import java.sql.DriverManager;
import java.sql.SQLException;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.context.support.TestPropertySourceUtils;

/** Crée une base vide par contexte de test sur un vrai PostgreSQL, et la supprime à la fermeture. */
class TestDatabase implements ApplicationContextInitializer<ConfigurableApplicationContext> {
  @Override
  public void initialize(ConfigurableApplicationContext context) {
    try {
      org.springframework.util.FileSystemUtils.deleteRecursively(java.nio.file.Path.of("target/donnees-test"));
    } catch (java.io.IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
    var url = System.getenv("TEST_DATABASE_URL");
    if (url == null) throw new IllegalStateException("Définissez TEST_DATABASE_URL, par exemple postgresql://postgres@localhost:5432/postgres");
    var uri = URI.create(url);
    var info = (uri.getUserInfo() + ":").split(":", -1);
    var server = "jdbc:postgresql://" + uri.getHost() + ":" + (uri.getPort() < 0 ? 5432 : uri.getPort()) + "/";
    var name = "enclume_test_" + ProcessHandle.current().pid() + "_" + System.nanoTime();
    execute(server + "postgres", info, "CREATE DATABASE " + name);
    TestPropertySourceUtils.addInlinedPropertiesToEnvironment(context,
        "spring.datasource.url=" + server + name, "spring.datasource.username=" + info[0], "spring.datasource.password=" + info[1]);
    Runtime.getRuntime().addShutdownHook(new Thread(() -> execute(server + "postgres", info, "DROP DATABASE IF EXISTS " + name + " WITH (FORCE)")));
  }

  private static void execute(String url, String[] info, String sql) {
    try (var connection = DriverManager.getConnection(url, info[0], info[1]); var statement = connection.createStatement()) {
      statement.execute(sql);
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }
}
