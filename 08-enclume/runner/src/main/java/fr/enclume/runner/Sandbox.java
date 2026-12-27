package fr.enclume.runner;

import java.io.IOException;
import java.nio.file.Path;
import java.util.function.Consumer;

/** Endroit où un travail s'exécute. */
interface Sandbox {
  /** Vérifie au démarrage que l'environnement convient. */
  void check() throws IOException, InterruptedException;

  /** Prépare le travail à partir de l'archive tar de son code, puis le lance. output reçoit la sortie au fil de l'eau. */
  Run start(Job job, Path source, Consumer<String> output) throws IOException, InterruptedException;

  interface Run {
    /** Attend la fin et renvoie le code de sortie. */
    int await() throws InterruptedException;

    /** Arrête tout, sans délai. Peut être appelé plusieurs fois, depuis un autre fil. */
    void kill();

    /** Efface ce que le travail a laissé. */
    void clean();
  }
}
