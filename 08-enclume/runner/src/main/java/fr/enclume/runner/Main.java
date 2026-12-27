package fr.enclume.runner;

import java.net.URI;
import java.time.Duration;

/** Exécuteur : demande des travaux au serveur, les exécute à l'écart et envoie leur journal. */
public final class Main {
  private Main() {}

  public static void main(String[] args) throws Exception {
    // Sinon, une branche ou un fichier au nom accentué ne pourrait pas être écrit sur le disque.
    if (!"UTF-8".equals(System.getProperty("sun.jnu.encoding"))) {
      System.err.println("Lancez ce programme avec LC_ALL=C.UTF-8.");
      System.exit(1);
    }
    var server = new Server(URI.create(required("SERVER_URL")), required("RUNNER_TOKEN"));
    var kind = setting("EXECUTOR", "docker");
    Sandbox sandbox = switch (kind) {
      case "docker" -> new DockerSandbox(setting("JOB_MEMORY", "2g"), setting("JOB_CPUS", "2"), setting("DOCKER_NETWORK", "bridge"));
      case "shell" -> new ShellSandbox();
      default -> throw new IllegalArgumentException("EXECUTOR vaut docker ou shell, pas " + kind);
    };
    sandbox.check();
    if (kind.equals("shell")) log("Attention : EXECUTOR=shell exécute les travaux sans isolation. À réserver à du code de confiance.");
    int count = Integer.parseInt(setting("CONCURRENCY", "2"));
    var worker = new Worker(server, sandbox, count);
    Runtime.getRuntime().addShutdownHook(new Thread(() -> worker.stop(Duration.ofSeconds(15))));
    log("Exécuteur prêt : " + count + " travaux à la fois, " + kind + ".");
    worker.run();
  }

  static void log(String message) {
    System.out.println(java.time.LocalTime.now().withNano(0) + " " + message);
  }

  private static String setting(String name, String fallback) {
    var value = System.getenv(name);
    return value == null || value.isBlank() ? fallback : value;
  }

  private static String required(String name) {
    var value = setting(name, null);
    if (value == null) {
      System.err.println("Définissez " + name + ".");
      System.exit(1);
    }
    return value;
  }
}
