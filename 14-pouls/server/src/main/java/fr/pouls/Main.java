package fr.pouls;

import java.nio.file.Path;
import java.time.Clock;

public final class Main {
  public static void main(String[] args) throws Exception {
    var password = env("POULS_PASSWORD", "");
    if (password.length() < 10) {
      System.err.println("POULS_PASSWORD doit contenir au moins 10 caractères.");
      System.exit(1);
    }
    int days = Integer.parseInt(env("POULS_RETENTION_DAYS", "30"));
    if (days < 1) throw new IllegalArgumentException("POULS_RETENTION_DAYS doit être au moins 1");
    var app = new App(new App.Settings(Integer.parseInt(env("PORT", "8091")), Path.of(env("POULS_DATA", "donnees")), password, days, env("TRUST_PROXY", "false").equals("true"), env("DEMO_DATA", "false").equals("true")), Clock.systemUTC());
    Runtime.getRuntime().addShutdownHook(new Thread(() -> { try { app.close(); } catch (Exception e) { e.printStackTrace(); } }));
  }

  private static String env(String name, String otherwise) {
    var value = System.getenv(name);
    return value == null || value.isBlank() ? otherwise : value;
  }
}
