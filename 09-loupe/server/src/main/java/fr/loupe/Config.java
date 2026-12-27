package fr.loupe;

import java.nio.file.Path;

/** Réglages, lus dans les variables d'environnement. */
public record Config(int port, String databaseUrl, String databaseUser, String databasePassword, Path data, int maxMegabytes, int extractSeconds, int passwordIterations, int attemptsPerMinute, boolean trustProxy, boolean demoData) {
  static Config fromEnvironment() {
    var url = System.getenv("DATABASE_URL");
    if (url == null) throw new IllegalStateException("Définissez DATABASE_URL, par exemple jdbc:postgresql://localhost:5432/loupe");
    return new Config(number("PORT", 8086), url, text("DATABASE_USER", "postgres"), text("DATABASE_PASSWORD", ""), Path.of(text("DATA_DIR", "data")), number("MAX_FILE_MEGABYTES", 50), number("EXTRACT_SECONDS", 60),
        number("PASSWORD_ITERATIONS", 600_000), number("ATTEMPTS_PER_MINUTE", 10), text("TRUST_PROXY", "false").equals("true"), text("DEMO_DATA", "false").equals("true"));
  }

  private static String text(String name, String fallback) {
    var value = System.getenv(name);
    return value == null || value.isEmpty() ? fallback : value;
  }

  private static int number(String name, int fallback) {
    try {
      return Integer.parseInt(text(name, Integer.toString(fallback)));
    } catch (NumberFormatException e) {
      throw new IllegalStateException(name + " doit être un nombre entier.");
    }
  }
}
