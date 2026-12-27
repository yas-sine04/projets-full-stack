package fr.tournee.solver;

import java.util.List;

/** Résultat du calcul. Les heures sont en secondes depuis minuit ; stop et vehicle sont des positions dans Problem. */
public record Solution(List<Route> routes, List<Unassigned> unassigned, long meters) {
  public record Visit(int stop, int arrival, int begin, int departure) {}

  public record Route(int vehicle, int departure, int arrival, long meters, int load, List<Visit> visits) {}

  public enum Reason {
    /** Dépasse la capacité de tous les véhicules. */
    TOO_LARGE,
    /** Même seule, aucune tournée ne permet d'y être à l'heure. */
    UNREACHABLE,
    /** Réalisable seule, mais plus de place ou de temps dans les tournées trouvées. */
    NO_ROOM
  }

  public record Unassigned(int stop, Reason reason) {}
}
