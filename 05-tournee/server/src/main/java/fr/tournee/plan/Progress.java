package fr.tournee.plan;

import fr.tournee.solver.Solution;

/** Avancement d'un calcul, tel qu'envoyé au navigateur. */
public record Progress(State state, long elapsedMillis, long limitMillis, long iterations, Solution solution) {
  public enum State {
    /** Aucun calcul en cours pour cette journée. */
    IDLE,
    WAITING,
    RUNNING,
    DONE,
    /** Les données ont changé pendant le calcul : résultat jeté. */
    DISCARDED,
    FAILED;

    boolean isFinal() {
      return this != WAITING && this != RUNNING;
    }
  }

  static final Progress NONE = new Progress(State.IDLE, 0, 0, 0, null);
}
