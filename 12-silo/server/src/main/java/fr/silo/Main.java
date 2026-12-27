package fr.silo;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

public final class Main {
  private Main() {}

  public static void main(String[] args) throws Exception {
    App app;
    try {
      app = new App(config(System.getenv()));
    } catch (java.io.IOException | IllegalArgumentException e) {
      System.err.println("Silo ne peut pas démarrer : " + e.getMessage());
      System.exit(1);
      return;
    }
    if (Boolean.parseBoolean(System.getenv("DEMO_DATA"))) Demo.fill(app.store);
    app.start();
    Runtime.getRuntime().addShutdownHook(new Thread(() -> {
      try { app.close(); } catch (Exception e) { System.err.println("Arrêt incomplet : " + e); }
    }));
  }

  static App.Config config(Map<String, String> env) {
    List<Path> disks = Arrays.stream(env.getOrDefault("SILO_DISKS", "").split(",")).map(String::trim).filter(s -> !s.isEmpty()).map(Path::of).toList();
    if (disks.isEmpty()) throw new IllegalArgumentException("SILO_DISKS doit donner les dossiers des disques, séparés par des virgules");
    String key = env.getOrDefault("SILO_ROOT_KEY", ""), secret = env.getOrDefault("SILO_ROOT_SECRET", "");
    if (!key.matches("[A-Za-z0-9._-]{3,64}")) throw new IllegalArgumentException("SILO_ROOT_KEY doit compter de 3 à 64 lettres, chiffres, points ou tirets");
    if (secret.length() < 16) throw new IllegalArgumentException("SILO_ROOT_SECRET doit compter au moins 16 caractères");
    String domain = env.getOrDefault("SILO_DOMAIN", "");
    return new App.Config(number(env, "PORT", 8089), disks, number(env, "SILO_PARITY", disks.size() >= 5 ? 2 : 1), (long) number(env, "SILO_RESERVE_MB", 512) << 20, key, secret, domain.isEmpty() ? null : domain);
  }

  private static int number(Map<String, String> env, String name, int fallback) {
    String value = env.getOrDefault(name, "");
    try {
      return value.isEmpty() ? fallback : Integer.parseInt(value);
    } catch (NumberFormatException e) {
      throw new IllegalArgumentException(name + " doit être un nombre entier");
    }
  }
}
