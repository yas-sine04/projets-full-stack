package fr.quai;

import org.slf4j.LoggerFactory;

public final class Main {
  private Main() {}

  public static void main(String[] args) {
    try {
      var app = new App(new App.Config(Integer.parseInt(env("PORT", "8088")), env("DATABASE_URL", "jdbc:postgresql://localhost:5432/quai"), env("DATABASE_USER", "postgres"), env("DATABASE_PASSWORD", ""),
          Integer.parseInt(env("PASSWORD_ITERATIONS", "600000")), Integer.parseInt(env("ATTEMPTS_PER_MINUTE", "10")), env("TRUST_PROXY", "false").equals("true"), env("DEMO_DATA", "false").equals("true"), env("ADMIN_EMAIL", ""), env("ADMIN_PASSWORD", "")));
      Runtime.getRuntime().addShutdownHook(new Thread(app::close));
      LoggerFactory.getLogger(Main.class).info("Quai écoute sur le port {}", app.port());
    } catch (Exception e) {
      LoggerFactory.getLogger(Main.class).error("Démarrage impossible", e);
      System.exit(1);
    }
  }

  private static String env(String name, String fallback) {
    var value = System.getenv(name);
    return value == null || value.isEmpty() ? fallback : value;
  }
}
