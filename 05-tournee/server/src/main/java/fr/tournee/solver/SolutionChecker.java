package fr.tournee.solver;

import java.util.HashSet;

/**
 * Contrôle une solution à partir des seules données de départ, sans rien partager avec le calcul. Aucun résultat
 * n'est enregistré sans être passé ici : une erreur du solveur ne peut pas devenir une feuille de route fausse.
 */
public final class SolutionChecker {
  private SolutionChecker() {}

  public static void check(Problem problem, Solution solution) {
    var stops = new HashSet<Integer>();
    var vehicles = new HashSet<Integer>();
    long total = 0;
    for (var route : solution.routes()) {
      require(vehicles.add(route.vehicle()), "véhicule utilisé deux fois");
      require(!route.visits().isEmpty(), "tournée vide");
      var vehicle = problem.vehicles().get(route.vehicle());
      require(route.departure() >= vehicle.start() * 60, "départ avant l'heure");
      int clock = route.departure();
      int at = 0;
      int load = 0;
      long meters = 0;
      for (var visit : route.visits()) {
        require(stops.add(visit.stop()), "livraison faite deux fois");
        var stop = problem.stops().get(visit.stop());
        int leg = problem.meters(at, visit.stop() + 1);
        clock += problem.travelSeconds(leg);
        require(visit.arrival() == clock, "heure d'arrivée fausse");
        clock = Math.max(clock, stop.open() * 60);
        require(visit.begin() == clock && clock <= stop.close() * 60, "horaire de livraison non respecté");
        clock += stop.service() * 60;
        require(visit.departure() == clock, "heure de fin fausse");
        load += stop.demand();
        meters += leg;
        at = visit.stop() + 1;
      }
      int back = problem.meters(at, 0);
      clock += problem.travelSeconds(back);
      meters += back;
      require(route.arrival() == clock && clock <= vehicle.end() * 60, "retour trop tardif");
      require(route.load() == load && load <= vehicle.capacity(), "véhicule surchargé");
      require(route.meters() == meters, "distance fausse");
      total += meters;
    }
    for (var missing : solution.unassigned()) require(stops.add(missing.stop()), "livraison à la fois faite et oubliée");
    require(stops.size() == problem.stops().size(), "livraison disparue");
    require(solution.meters() == total, "distance totale fausse");
  }

  private static void require(boolean condition, String message) {
    if (!condition) throw new IllegalStateException("Solution invalide : " + message);
  }
}
