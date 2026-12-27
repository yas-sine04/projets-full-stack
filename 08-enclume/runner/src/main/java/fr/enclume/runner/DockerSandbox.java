package fr.enclume.runner;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/** Un conteneur neuf par travail, aux ressources et aux droits limités, effacé ensuite. */
final class DockerSandbox implements Sandbox {
  private static final String FOLDER = "/travail";
  private final String memory;
  private final String cpus;
  private final String network;

  DockerSandbox(String memory, String cpus, String network) {
    this.memory = memory;
    this.cpus = cpus;
    this.network = network;
  }

  @Override
  public void check() throws IOException, InterruptedException {
    Processes.run(new ProcessBuilder("docker", "version", "--format", "{{.Server.Version}}"));
    // Conteneurs laissés par un arrêt brutal de cet exécuteur sur cette machine.
    var left = Processes.run(new ProcessBuilder("docker", "ps", "-aq", "--filter", "label=fr.enclume.executeur=" + owner()));
    if (!left.isEmpty()) {
      var command = new ArrayList<>(List.of("docker", "rm", "-f"));
      command.addAll(left.lines().toList());
      Processes.run(new ProcessBuilder(command));
    }
  }

  private static String owner() {
    var name = System.getenv("HOSTNAME");
    return name == null ? "local" : name;
  }

  List<String> create(Job job, String name) {
    var command = new ArrayList<>(List.of("docker", "create", "--quiet", "--name", name, "--label", "fr.enclume.executeur=" + owner(), "--workdir", FOLDER,
        "--memory", memory, "--memory-swap", memory, "--cpus", cpus, "--pids-limit", "1024", "--network", network, "--security-opt", "no-new-privileges", "--cap-drop", "ALL"));
    // De quoi installer des paquets dans le conteneur, rien de plus.
    for (var capability : List.of("CHOWN", "DAC_OVERRIDE", "FOWNER", "SETGID", "SETUID")) command.addAll(List.of("--cap-add", capability));
    job.variables().forEach((k, v) -> command.addAll(List.of("--env", k + "=" + v)));
    command.addAll(List.of("--init", "--entrypoint", "sh", "--", job.image(), "-c", job.shell()));
    return command;
  }

  @Override
  public Run start(Job job, Path source, Consumer<String> output) throws IOException, InterruptedException {
    var name = "enclume-" + job.id() + "-" + UUID.randomUUID().toString().substring(0, 8);
    Process process;
    Thread pump;
    try {
      Processes.run(new ProcessBuilder(create(job, name)));
      // Docker extrait lui-même l'archive dans le conteneur : rien n'est écrit sur cette machine.
      var copy = new ProcessBuilder("docker", "cp", "-", name + ":" + FOLDER).redirectInput(source.toFile()).redirectErrorStream(true).start();
      var message = new String(copy.getInputStream().readAllBytes());
      if (copy.waitFor() != 0) throw new IOException("Copie du code : " + message.strip());
      process = new ProcessBuilder("docker", "start", "--attach", name).redirectErrorStream(true).start();
      process.getOutputStream().close();
      pump = Processes.pump(process, output);
    } catch (IOException | InterruptedException e) {
      remove(name);
      throw e;
    }
    return new Run() {
      @Override
      public int await() throws InterruptedException {
        int code = process.waitFor();
        pump.join(5_000);
        return code;
      }

      @Override
      public void kill() {
        remove(name);
        process.destroyForcibly();
      }

      @Override
      public void clean() {
        remove(name);
      }
    };
  }

  private static void remove(String name) {
    try {
      new ProcessBuilder("docker", "rm", "--force", "--volumes", name).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start().waitFor();
    } catch (IOException e) {
      Main.log("Conteneur non effacé : " + name);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
