package fr.tournee.solver;

import fr.tournee.solver.Problem.Stop;
import fr.tournee.solver.Problem.Vehicle;
import fr.tournee.solver.Solution.Reason;
import fr.tournee.solver.Solution.Route;
import fr.tournee.solver.Solution.Unassigned;
import fr.tournee.solver.Solution.Visit;
import java.util.ArrayList;
import java.util.Arrays;

/**
 * Ensemble de tournées modifiable, toujours réalisable.
 *
 * <p>Pour chaque position on garde le début de service au plus tôt et au plus tard. Savoir si une livraison peut
 * s'insérer à un endroit se décide alors en temps constant, sans recalculer la tournée.
 */
final class Routes {
  static final int INFEASIBLE = Integer.MAX_VALUE;

  /** Données converties une fois pour toutes en tableaux. Partagées, jamais modifiées. */
  static final class Data {
    final int stops;
    final int vehicles;
    final int[][] meters;
    final int[][] travel;
    final int[] demand;
    final int[] service;
    final int[] open;
    final int[] close;
    final int[] capacity;
    final int[] start;
    final int[] end;

    Data(Problem problem) {
      stops = problem.stops().size();
      vehicles = problem.vehicles().size();
      int size = stops + 1;
      meters = new int[size][size];
      travel = new int[size][size];
      for (int i = 0; i < size; i++) {
        for (int j = 0; j < i; j++) {
          meters[i][j] = meters[j][i] = problem.meters(i, j);
          travel[i][j] = travel[j][i] = problem.travelSeconds(meters[i][j]);
        }
      }
      demand = new int[size];
      service = new int[size];
      open = new int[size];
      close = new int[size];
      for (int i = 1; i < size; i++) {
        Stop s = problem.stops().get(i - 1);
        demand[i] = s.demand();
        service[i] = s.service() * 60;
        open[i] = s.open() * 60;
        close[i] = s.close() * 60;
      }
      capacity = problem.vehicles().stream().mapToInt(Vehicle::capacity).toArray();
      start = problem.vehicles().stream().mapToInt(v -> v.start() * 60).toArray();
      end = problem.vehicles().stream().mapToInt(v -> v.end() * 60).toArray();
    }
  }

  final Data data;
  /** Livraisons du véhicule v aux positions 0 à length[v] - 1. */
  final int[][] stops;
  final int[] length;
  private final int[] load;
  private final int[][] earliest;
  private final int[][] latest;
  /** Livraisons non planifiées, aux positions 0 à missing - 1. */
  final int[] pool;
  int missing;
  long meters;

  Routes(Data data) {
    this.data = data;
    stops = new int[data.vehicles][data.stops];
    earliest = new int[data.vehicles][data.stops];
    latest = new int[data.vehicles][data.stops];
    length = new int[data.vehicles];
    load = new int[data.vehicles];
    pool = new int[data.stops];
    for (int i = 0; i < data.stops; i++) pool[i] = i + 1;
    missing = data.stops;
  }

  void copyFrom(Routes other) {
    for (int v = 0; v < data.vehicles; v++) {
      int n = other.length[v];
      System.arraycopy(other.stops[v], 0, stops[v], 0, n);
      System.arraycopy(other.earliest[v], 0, earliest[v], 0, n);
      System.arraycopy(other.latest[v], 0, latest[v], 0, n);
      length[v] = n;
      load[v] = other.load[v];
    }
    System.arraycopy(other.pool, 0, pool, 0, other.missing);
    missing = other.missing;
    meters = other.meters;
  }

  /** Mètres ajoutés en insérant la livraison à cette position, ou INFEASIBLE. */
  int insertionCost(int stop, int v, int position) {
    int[] route = stops[v];
    int before = position == 0 ? 0 : route[position - 1];
    int after = position == length[v] ? 0 : route[position];
    int leave = position == 0 ? data.start[v] : earliest[v][position - 1] + data.service[before];
    int begin = Math.max(data.open[stop], leave + data.travel[before][stop]);
    if (begin > data.close[stop]) return INFEASIBLE;
    int next = begin + data.service[stop] + data.travel[stop][after];
    if (next > (position == length[v] ? data.end[v] : latest[v][position])) return INFEASIBLE;
    return data.meters[before][stop] + data.meters[stop][after] - data.meters[before][after];
  }

  boolean fits(int stop, int v) {
    return load[v] + data.demand[stop] <= data.capacity[v];
  }

  /** Insère la livraison présente à cet indice de la réserve. */
  void insert(int poolIndex, int v, int position) {
    int stop = pool[poolIndex];
    meters += insertionCost(stop, v, position);
    pool[poolIndex] = pool[--missing];
    System.arraycopy(stops[v], position, stops[v], position + 1, length[v] - position);
    stops[v][position] = stop;
    length[v]++;
    load[v] += data.demand[stop];
    schedule(v);
  }

  /** Mètres économisés en retirant la livraison à cette position. */
  int removalGain(int v, int position) {
    int before = position == 0 ? 0 : stops[v][position - 1];
    int after = position == length[v] - 1 ? 0 : stops[v][position + 1];
    int stop = stops[v][position];
    return data.meters[before][stop] + data.meters[stop][after] - data.meters[before][after];
  }

  void remove(int v, int position) {
    int stop = stops[v][position];
    meters -= removalGain(v, position);
    pool[missing++] = stop;
    System.arraycopy(stops[v], position + 1, stops[v], position, length[v] - position - 1);
    length[v]--;
    load[v] -= data.demand[stop];
    schedule(v);
  }

  private void schedule(int v) {
    int[] route = stops[v];
    int at = 0;
    int leave = data.start[v];
    for (int i = 0; i < length[v]; i++) {
      int stop = route[i];
      earliest[v][i] = Math.max(data.open[stop], leave + data.travel[at][stop]);
      leave = earliest[v][i] + data.service[stop];
      at = stop;
    }
    int next = 0;
    int limit = data.end[v];
    for (int i = length[v] - 1; i >= 0; i--) {
      int stop = route[i];
      latest[v][i] = Math.min(data.close[stop], limit - data.travel[stop][next] - data.service[stop]);
      limit = latest[v][i];
      next = stop;
    }
  }

  Solution toSolution() {
    var out = new ArrayList<Route>();
    for (int v = 0; v < data.vehicles; v++) {
      if (length[v] == 0) continue;
      var visits = new ArrayList<Visit>();
      int first = stops[v][0];
      // Inutile de partir tôt pour attendre devant la première porte.
      int departure = earliest[v][0] - data.travel[0][first];
      int leave = departure;
      int at = 0;
      long total = 0;
      for (int i = 0; i < length[v]; i++) {
        int stop = stops[v][i];
        int arrival = leave + data.travel[at][stop];
        int begin = Math.max(arrival, data.open[stop]);
        leave = begin + data.service[stop];
        visits.add(new Visit(stop - 1, arrival, begin, leave));
        total += data.meters[at][stop];
        at = stop;
      }
      total += data.meters[at][0];
      out.add(new Route(v, departure, leave + data.travel[at][0], total, load[v], visits));
    }
    var left = Arrays.stream(pool, 0, missing).sorted().mapToObj(s -> new Unassigned(s - 1, reason(s))).toList();
    return new Solution(out, left, meters);
  }

  private Reason reason(int stop) {
    var empty = new Routes(data);
    boolean carried = false;
    for (int v = 0; v < data.vehicles; v++) {
      if (!empty.fits(stop, v)) continue;
      carried = true;
      if (empty.insertionCost(stop, v, 0) != INFEASIBLE) return Reason.NO_ROOM;
    }
    return carried ? Reason.UNREACHABLE : Reason.TOO_LARGE;
  }
}
