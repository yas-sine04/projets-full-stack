package fr.tournee.solver;

import java.util.SplittableRandom;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Tournées de véhicules avec capacités et horaires, par recherche à grand voisinage (ALNS).
 *
 * <p>À chaque itération on retire une partie des livraisons, choisies de façon variée, puis on les réinsère au
 * mieux. Un résultat un peu moins bon est parfois accepté, de moins en moins souvent (recuit simulé), pour sortir
 * des optimums locaux. On cherche d'abord à livrer tout le monde, ensuite à rouler le moins possible.
 */
public final class Solver {
  /** Limites du calcul : la première atteinte l'arrête. */
  public record Limits(long millis, long iterations) {}

  private final Routes.Data data;
  private final SplittableRandom random;
  /** Équivalent en mètres d'une livraison oubliée, pour comparer les solutions intermédiaires. */
  private final double missingPenalty;

  private long iterations;

  public Solver(Problem problem, long seed) {
    data = new Routes.Data(problem);
    random = new SplittableRandom(seed);
    int farthest = 0;
    for (int i = 1; i <= data.stops; i++) farthest = Math.max(farthest, data.meters[0][i]);
    missingPenalty = 4.0 * farthest + 1000;
  }

  /** Itérations effectuées ; lisible depuis onImprovement. */
  public long iterations() {
    return iterations;
  }

  /** Améliore jusqu'à la limite ou l'arrêt demandé. Signale chaque progrès, à commencer par la première solution. */
  public Solution solve(Limits limits, BooleanSupplier stopped, Consumer<Solution> onImprovement) {
    long begin = System.nanoTime();
    var current = new Routes(data);
    repair(current, true, 0);
    var best = new Routes(data);
    best.copyFrom(current);
    onImprovement.accept(best.toSolution());
    if (data.stops == 0 || data.vehicles == 0) return best.toSolution();

    var candidate = new Routes(data);
    // Au départ, une solution 5 % plus longue est acceptée une fois sur deux.
    double startTemperature = 0.05 * Math.max(1, cost(current)) / Math.log(2);
    while (iterations < limits.iterations() && !stopped.getAsBoolean()) {
      double elapsed = (System.nanoTime() - begin) / 1e6;
      if (elapsed >= limits.millis()) break;
      double progress = Math.max(elapsed / limits.millis(), (double) iterations / limits.iterations());
      double temperature = startTemperature * Math.pow(0.001, progress);
      iterations++;

      candidate.copyFrom(current);
      destroy(candidate);
      repair(candidate, random.nextBoolean(), random.nextInt(3) == 0 ? 0.15 : 0);

      double worse = cost(candidate) - cost(current);
      if (worse <= 0 || random.nextDouble() < Math.exp(-worse / temperature)) current.copyFrom(candidate);
      if (candidate.missing < best.missing || candidate.missing == best.missing && candidate.meters < best.meters) {
        best.copyFrom(candidate);
        onImprovement.accept(best.toSolution());
      }
    }
    return best.toSolution();
  }

  private double cost(Routes routes) {
    return routes.meters + routes.missing * missingPenalty;
  }

  // Destruction

  private void destroy(Routes routes) {
    int planned = data.stops - routes.missing;
    if (planned == 0) return;
    int most = Math.min(planned, Math.max(4, Math.min(40, planned * 2 / 5)));
    int count = 1 + random.nextInt(most);
    switch (random.nextInt(4)) {
      case 0 -> removeRandom(routes, count);
      case 1 -> removeWorst(routes, count);
      case 2 -> removeRelated(routes, count);
      default -> removeRoute(routes);
    }
  }

  private void removeRandom(Routes routes, int count) {
    for (int i = 0; i < count; i++) {
      int index = random.nextInt(data.stops - routes.missing);
      int v = 0;
      while (index >= routes.length[v]) index -= routes.length[v++];
      routes.remove(v, index);
    }
  }

  /** Retire les livraisons qui imposent les plus grands détours, avec un peu de hasard. */
  private void removeWorst(Routes routes, int count) {
    for (int i = 0; i < count; i++) {
      double worst = -1;
      int worstVehicle = -1;
      int worstPosition = -1;
      for (int v = 0; v < data.vehicles; v++) {
        for (int p = 0; p < routes.length[v]; p++) {
          double gain = (routes.removalGain(v, p) + 1) * (0.5 + random.nextDouble());
          if (gain > worst) {
            worst = gain;
            worstVehicle = v;
            worstPosition = p;
          }
        }
      }
      routes.remove(worstVehicle, worstPosition);
    }
  }

  /** Retire des livraisons proches les unes des autres : ce sont celles qui ont une chance de s'échanger. */
  private void removeRelated(Routes routes, int count) {
    int center = 1 + random.nextInt(data.stops);
    for (int i = 0; i < count; i++) {
      double nearest = Double.MAX_VALUE;
      int vehicle = -1;
      int position = -1;
      for (int v = 0; v < data.vehicles; v++) {
        for (int p = 0; p < routes.length[v]; p++) {
          double distance = (data.meters[center][routes.stops[v][p]] + 1) * (0.5 + random.nextDouble());
          if (distance < nearest) {
            nearest = distance;
            vehicle = v;
            position = p;
          }
        }
      }
      routes.remove(vehicle, position);
    }
  }

  private void removeRoute(Routes routes) {
    int v = random.nextInt(data.vehicles);
    // Une très longue tournée n'est vidée qu'en partie, pour garder des itérations rapides.
    for (int i = Math.min(routes.length[v], 40); i > 0; i--) routes.remove(v, random.nextInt(routes.length[v]));
  }

  // Réparation

  /**
   * Réinsère tout ce qui peut l'être. Avec regret, on place d'abord la livraison qui aurait le plus à perdre à
   * attendre (écart entre ses deux meilleurs véhicules) ; sinon la moins coûteuse. noise perturbe les coûts.
   */
  private void repair(Routes routes, boolean regret, double noise) {
    int vehicles = data.vehicles;
    // Meilleure insertion de chaque livraison dans chaque véhicule ; seul le véhicule modifié est recalculé.
    int[][] costs = new int[data.stops + 1][];
    int[][] positions = new int[data.stops + 1][];
    for (int i = 0; i < routes.missing; i++) {
      int stop = routes.pool[i];
      costs[stop] = new int[vehicles];
      positions[stop] = new int[vehicles];
      for (int v = 0; v < vehicles; v++) evaluate(routes, stop, v, costs[stop], positions[stop], noise);
    }
    while (true) {
      int chosen = -1;
      int chosenVehicle = -1;
      double chosenScore = Double.NEGATIVE_INFINITY;
      for (int i = 0; i < routes.missing; i++) {
        int[] cost = costs[routes.pool[i]];
        int first = -1;
        long second = Routes.INFEASIBLE;
        for (int v = 0; v < vehicles; v++) {
          if (cost[v] == Routes.INFEASIBLE) continue;
          if (first < 0 || cost[v] < cost[first]) {
            second = first < 0 ? Routes.INFEASIBLE : cost[first];
            first = v;
          } else if (cost[v] < second) {
            second = cost[v];
          }
        }
        if (first < 0) continue;
        // À regret égal (un seul véhicule possible, par exemple), le moins cher passe devant.
        double score = regret ? (double) (second - cost[first]) - cost[first] * 1e-3 : -cost[first];
        if (score > chosenScore) {
          chosenScore = score;
          chosen = i;
          chosenVehicle = first;
        }
      }
      if (chosen < 0) return;
      routes.insert(chosen, chosenVehicle, positions[routes.pool[chosen]][chosenVehicle]);
      for (int i = 0; i < routes.missing; i++) {
        int stop = routes.pool[i];
        evaluate(routes, stop, chosenVehicle, costs[stop], positions[stop], noise);
      }
    }
  }

  private void evaluate(Routes routes, int stop, int v, int[] costs, int[] positions, double noise) {
    costs[v] = Routes.INFEASIBLE;
    if (!routes.fits(stop, v)) return;
    for (int p = 0; p <= routes.length[v]; p++) {
      int cost = routes.insertionCost(stop, v, p);
      if (cost == Routes.INFEASIBLE) continue;
      if (noise > 0) cost = (int) (cost * (1 + noise * (random.nextDouble() - 0.5)));
      if (cost < costs[v]) {
        costs[v] = cost;
        positions[v] = p;
      }
    }
  }
}
