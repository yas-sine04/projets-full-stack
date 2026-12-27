package fr.enclume.runner;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.function.Consumer;

/** Exécute directement sur la machine, dans un dossier temporaire. Aucune isolation. */
final class ShellSandbox implements Sandbox {
  @Override
  public void check() throws IOException, InterruptedException {
    Processes.run(new ProcessBuilder("tar", "--version"));
  }

  @Override
  public Run start(Job job, Path source, Consumer<String> output) throws IOException, InterruptedException {
    var folder = Files.createTempDirectory("enclume-");
    Process process;
    try {
      Processes.run(new ProcessBuilder("tar", "-xf", source.toString(), "-C", folder.toString()));
      var command = new ProcessBuilder("sh", "-c", job.shell()).directory(folder.toFile()).redirectErrorStream(true);
      // Le jeton de l'exécuteur ne doit pas être visible des travaux.
      var environment = command.environment();
      var path = environment.get("PATH");
      environment.clear();
      environment.put("PATH", path);
      environment.put("HOME", folder.toString());
      environment.put("LANG", "C.UTF-8");
      environment.putAll(job.variables());
      process = command.start();
      process.getOutputStream().close();
    } catch (IOException | InterruptedException e) {
      delete(folder);
      throw e;
    }
    var pump = Processes.pump(process, output);
    return new Run() {
      @Override
      public int await() throws InterruptedException {
        int code = process.waitFor();
        // Un programme laissé en arrière-plan garderait la sortie ouverte.
        pump.join(2_000);
        return code;
      }

      @Override
      public void kill() {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
      }

      @Override
      public void clean() {
        kill();
        delete(folder);
      }
    };
  }

  private static void delete(Path folder) {
    try (var files = Files.walk(folder)) {
      for (var file : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(file);
    } catch (IOException e) {
      Main.log("Dossier temporaire non effacé : " + folder);
    }
  }
}
