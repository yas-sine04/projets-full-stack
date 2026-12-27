package fr.tournee.solver;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import fr.tournee.solver.Problem.Point;
import fr.tournee.solver.Problem.Stop;
import fr.tournee.solver.Problem.Vehicle;
import fr.tournee.solver.Solution.Reason;
import fr.tournee.solver.Solver.Limits;
import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class SolverTest {
  private static final Point LYON = new Point(45.75, 4.85);
  private static final Stop NEAR = stop(45.76, 4.86, 1, 0, 1439);

  private static Stop stop(double lat, double lon, int demand, int open, int close) {
    return new Stop(new Point(lat, lon), demand, 5, open, close);
  }

  private static Solution solve(Problem problem, long iterations) {
    var solution = new Solver(problem, 42).solve(new Limits(60_000, iterations), () -> false, s -> SolutionChecker.check(problem, s));
    SolutionChecker.check(problem, solution);
    return solution;
  }

  /** Problème aléatoire. tightness va de 0 (aucune contrainte gênante) à 1 (horaires et capacités serrés). */
  static Problem random(long seed, int stops, int vehicles, double tightness) {
    var random = new SplittableRandom(seed);
    var list = IntStream.range(0, stops).mapToObj(i -> {
      int width = (int) (600 - 520 * tightness * random.nextDouble());
      int open = 480 + random.nextInt(Math.max(1, 600 - width));
      return new Stop(new Point(45.75 + (random.nextDouble() - 0.5) * 0.3, 4.85 + (random.nextDouble() - 0.5) * 0.4),
          1 + random.nextInt(9), 3 + random.nextInt(10), open, open + width);
    }).toList();
    int demand = list.stream().mapToInt(Stop::demand).sum();
    int capacity = Math.max(9, (int) Math.ceil(demand * (2 - 0.9 * tightness) / vehicles));
    return new Problem(LYON, 35, IntStream.range(0, vehicles).mapToObj(i -> new Vehicle(capacity, 480, 1080)).toList(), list);
  }

  @Test
  void casVides() {
    assertThat(solve(new Problem(LYON, 30, List.of(new Vehicle(10, 480, 1080)), List.of()), 10).routes()).isEmpty();
    var noVehicle = solve(new Problem(LYON, 30, List.of(), List.of(NEAR)), 10);
    assertThat(noVehicle.unassigned()).hasSize(1);
  }

  @Test
  void expliqueLesLivraisonsImpossibles() {
    var vehicles = List.of(new Vehicle(10, 480, 540));
    var solution = solve(new Problem(LYON, 30, vehicles, List.of(
        stop(45.76, 4.86, 11, 0, 1439), // trop volumineuse
        stop(48.85, 2.35, 1, 0, 1439), // Paris
        stop(45.76, 4.86, 1, 0, 400), // fermée avant le premier départ
        stop(45.76, 4.86, 6, 0, 1439),
        stop(45.76, 4.86, 6, 0, 1439))), 200);
    assertThat(solution.unassigned()).extracting(Solution.Unassigned::reason)
        .containsExactlyInAnyOrder(Reason.TOO_LARGE, Reason.UNREACHABLE, Reason.UNREACHABLE, Reason.NO_ROOM);
  }

  @Test
  void attendLOuvertureSansPartirTropTot() {
    var solution = solve(new Problem(LYON, 30, List.of(new Vehicle(10, 480, 1080)), List.of(stop(45.76, 4.86, 1, 600, 660))), 10);
    var route = solution.routes().getFirst();
    assertThat(route.visits().getFirst().arrival()).isEqualTo(600 * 60);
    assertThat(route.departure()).isGreaterThan(480 * 60);
  }

  @Test
  void accepteLesLimitesExactesEtRefuseUneMinuteDeMoins() {
    // Aller, 5 minutes sur place, retour : on calcule la fin de service minimale puis on la réduit d'une minute.
    var free = solve(new Problem(LYON, 30, List.of(new Vehicle(1, 480, 1080)), List.of(NEAR)), 10).routes().getFirst();
    int end = (int) Math.ceil(free.arrival() / 60.0);
    assertThat(solve(new Problem(LYON, 30, List.of(new Vehicle(1, 480, end)), List.of(NEAR)), 10).unassigned()).isEmpty();
    assertThat(solve(new Problem(LYON, 30, List.of(new Vehicle(1, 480, end - 1)), List.of(NEAR)), 10).unassigned()).hasSize(1);
  }

  /** Sur de petits cas, on compare à l'optimum obtenu en essayant toutes les tournées possibles. */
  @ParameterizedTest
  @ValueSource(longs = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12})
  void trouveLOptimumSurLesPetitsCas(long seed) {
    var problem = random(seed, 7, 2, seed % 3 / 2.0);
    var found = solve(problem, 5_000);
    var optimum = new BruteForce(problem);
    assertThat(found.unassigned()).hasSize(optimum.missing);
    assertThat(found.meters()).isEqualTo(optimum.meters);
  }

  @ParameterizedTest
  @ValueSource(longs = {1, 2, 3, 4, 5, 6, 7, 8})
  void resteValideEtNeFaitQueProgresser(long seed) {
    var problem = random(seed, 60, 5, seed / 8.0);
    var steps = new ArrayList<Solution>();
    var last = new Solver(problem, seed).solve(new Limits(60_000, 3_000), () -> false, steps::add);
    steps.forEach(s -> SolutionChecker.check(problem, s));
    for (int i = 1; i < steps.size(); i++) {
      var a = steps.get(i - 1);
      var b = steps.get(i);
      assertThat(b.unassigned().size() < a.unassigned().size() || b.unassigned().size() == a.unassigned().size() && b.meters() < a.meters()).isTrue();
    }
    assertThat(last).isEqualTo(steps.getLast());
    // Le calcul doit apporter un vrai gain sur la première solution venue.
    assertThat(last.unassigned().size() < steps.getFirst().unassigned().size() || last.meters() < steps.getFirst().meters() * 0.97).isTrue();
  }

  @Test
  void memeGraineMemeResultat() {
    var problem = random(5, 50, 4, 0.5);
    assertThat(solve(problem, 1_000)).isEqualTo(solve(problem, 1_000));
  }

  @Test
  void respecteLaLimiteDeTempsEtLArret() {
    var problem = random(3, 200, 8, 0.6);
    long begin = System.nanoTime();
    SolutionChecker.check(problem, new Solver(problem, 1).solve(new Limits(500, Long.MAX_VALUE), () -> false, s -> {}));
    assertThat((System.nanoTime() - begin) / 1e6).isBetween(450.0, 2_500.0);

    var stopped = new AtomicBoolean();
    var solver = new Solver(problem, 1);
    SolutionChecker.check(problem, solver.solve(new Limits(60_000, Long.MAX_VALUE), stopped::get, s -> stopped.set(true)));
    assertThat(solver.iterations()).isZero();
  }

  @Test
  void leControleurDetecteLesErreurs() {
    var problem = random(1, 10, 2, 0);
    var good = solve(problem, 200);
    var route = good.routes().getFirst();
    var others = good.routes().subList(1, good.routes().size());
    assertThatThrownBy(() -> SolutionChecker.check(problem, new Solution(others, good.unassigned(), good.meters() - route.meters()))).hasMessageContaining("disparue");
    assertThatThrownBy(() -> SolutionChecker.check(problem, new Solution(good.routes(), good.unassigned(), good.meters() - 1))).hasMessageContaining("distance totale");
    var early = new Solution.Route(route.vehicle(), route.departure() - 60, route.arrival(), route.meters(), route.load(), route.visits());
    var changed = new ArrayList<>(others);
    changed.add(early);
    assertThatThrownBy(() -> SolutionChecker.check(problem, new Solution(changed, good.unassigned(), good.meters()))).isInstanceOf(IllegalStateException.class);
    var small = new Problem(problem.depot(), problem.speedKmh(), List.of(new Vehicle(1, 480, 1080), new Vehicle(1, 480, 1080)), problem.stops());
    assertThatThrownBy(() -> SolutionChecker.check(small, good)).hasMessageContaining("surchargé");
  }

  /** Essaie toutes les affectations et tous les ordres. Volontairement naïf. */
  private static final class BruteForce {
    int missing = Integer.MAX_VALUE;
    long meters = Long.MAX_VALUE;
    private final Problem problem;

    BruteForce(Problem problem) {
      this.problem = problem;
      extend(0, 0, problem.vehicles().getFirst().start() * 60, 0, 0, 0);
    }

    /** Véhicule v, au point at, prêt à repartir à clock ; visited est l'ensemble des livraisons faites. */
    private void extend(int v, int at, int clock, int load, int visited, long driven) {
      var vehicle = problem.vehicles().get(v);
      int home = problem.meters(at, 0);
      if (clock + problem.travelSeconds(home) <= vehicle.end() * 60) {
        if (v + 1 < problem.vehicles().size()) {
          extend(v + 1, 0, problem.vehicles().get(v + 1).start() * 60, 0, visited, driven + home);
        } else {
          int left = problem.stops().size() - Integer.bitCount(visited);
          if (left < missing || left == missing && driven + home < meters) {
            missing = left;
            meters = driven + home;
          }
        }
      }
      for (int i = 0; i < problem.stops().size(); i++) {
        var stop = problem.stops().get(i);
        if ((visited & 1 << i) != 0 || load + stop.demand() > vehicle.capacity()) continue;
        int leg = problem.meters(at, i + 1);
        int begin = Math.max(stop.open() * 60, clock + problem.travelSeconds(leg));
        if (begin <= stop.close() * 60) extend(v, i + 1, begin + stop.service() * 60, load + stop.demand(), visited | 1 << i, driven + leg);
      }
    }
  }
}
