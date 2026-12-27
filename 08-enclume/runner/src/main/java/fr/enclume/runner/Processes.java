package fr.enclume.runner;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;

final class Processes {
  private Processes() {}

  /** Transmet la sortie au fur et à mesure. Les accents coupés entre deux lectures sont recollés par le décodeur. */
  static Thread pump(Process process, Consumer<String> output) {
    return Thread.startVirtualThread(() -> {
      try (var reader = new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8)) {
        var buffer = new char[8_192];
        int count;
        while ((count = reader.read(buffer)) >= 0) output.accept(new String(buffer, 0, count));
      } catch (IOException e) {
        // Le processus a été tué.
      }
    });
  }

  /** Exécute une commande courte ; échoue avec sa sortie si elle échoue. */
  static String run(ProcessBuilder command) throws IOException, InterruptedException {
    var process = command.redirectErrorStream(true).start();
    process.getOutputStream().close();
    var output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
    if (process.waitFor() != 0) throw new IOException(output.isEmpty() ? "Échec de " + command.command().getFirst() : output);
    return output;
  }
}
