package fr.quai.plan;

import static org.assertj.core.api.Assertions.assertThat;

import fr.quai.plan.Raptor.Access;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/** Compare l'algorithme à un calcul naïf, écrit sans rien partager avec lui sauf les horaires. */
class RaptorTest {
  private static final LocalDate MONDAY = LocalDate.of(2026, 3, 2);
  private static final int NEVER = Integer.MAX_VALUE / 4;

  record Option(int depart, int arrive, int rides) {
    boolean beats(Option o) {
      return depart >= o.depart && arrive <= o.arrive && rides <= o.rides && !equals(o);
    }
  }

  /** Petit réseau tiré au hasard, avec retards, suppressions, fermetures et courses après minuit. */
  static final class World {
    final Timetable timetable;
    final Changes changes;
    final int stops;

    World(Random random, ZoneId zone, LocalDate first) {
      stops = 4 + random.nextInt(9);
      double[] lat = random.doubles(stops, 48, 48.012).toArray();
      double[] lon = random.doubles(stops, 2, 2.02).toArray();
      var rules = new ArrayList<Walks.Rule>();
      for (int i = 0; i < 3; i++) rules.add(new Walks.Rule(random.nextInt(stops), random.nextInt(stops), random.nextInt(5) == 0 ? -1 : random.nextInt(400)));
      var walks = Walks.build(lat, lon, 400, rules);
      var points = new Timetable.Stop[stops];
      var stations = new Timetable.Station[stops];
      for (int i = 0; i < stops; i++) {
        points[i] = new Timetable.Stop("s" + i, "S" + i, "", lat[i], lon[i], i, random.nextInt(4) > 0);
        stations[i] = new Timetable.Station("s" + i, "S" + i, "", lat[i], lon[i], new int[] {i});
      }
      var trips = new ArrayList<Timetable.Trip>();
      while (trips.size() < 30) {
        int size = 2 + random.nextInt(5);
        int[] path = random.ints(size, 0, stops).toArray();
        byte[] flags = new byte[size];
        for (int i = 0; i < size; i++) flags[i] = (byte) (random.nextInt(8) == 0 ? random.nextInt(4) : 3);
        int service = random.nextInt(3);
        for (int n = 1 + random.nextInt(6); n > 0; n--) {
          int[] arrive = new int[size], depart = new int[size];
          int time = random.nextInt(4) == 0 ? 23 * 3600 + random.nextInt(7200) : 7 * 3600 + random.nextInt(10_800);
          for (int i = 0; i < size; i++) {
            arrive[i] = time;
            depart[i] = time += random.nextInt(3) * 60;
            time += 60 * random.nextInt(20);
          }
          trips.add(new Timetable.Trip("t" + trips.size(), 0, "", service, random.nextInt(4) > 0, path, arrive, depart, flags));
        }
      }
      var services = new BitSet[3];
      for (int i = 0; i < 3; i++) services[i] = BitSet.valueOf(new long[] {random.nextInt(128)});
      timetable = new Timetable("", zone, first, first.plusDays(6), points, stations, new Timetable.Line[0], trips.toArray(Timetable.Trip[]::new), services, walks);

      var cancelled = new HashSet<Changes.TripDay>();
      var delays = new HashMap<Changes.TripDay, Changes.Delay>();
      for (int i = 0; i < 12; i++) {
        var key = new Changes.TripDay(random.nextInt(trips.size()), first.plusDays(random.nextInt(4)));
        if (random.nextInt(3) == 0) cancelled.add(key);
        else delays.put(key, new Changes.Delay(random.nextInt(trips.get(key.trip()).stops().length), 60 * random.nextInt(40)));
      }
      var closed = new BitSet();
      closed.set(random.nextInt(stops));
      long start = Timetable.origin(first.plusDays(1), zone) + 8 * 3600;
      changes = random.nextInt(3) == 0 ? Changes.NONE : new Changes(cancelled, delays, List.of(new Changes.Closure(closed, start, start + 3600)));
    }

    /** Tous les véhicules : arrêts, arrivées et départs réels en secondes Unix, droits de monter et descendre. */
    record Vehicle(int[] stops, long[] arrive, long[] depart, boolean[] board, boolean[] alight) {}

    List<Vehicle> vehicles(boolean accessible) {
      var all = new ArrayList<Vehicle>();
      // La veille, le jour même et le lendemain : ce que couvre un Day.
      for (int d = 0; d < 3; d++) {
        var date = timetable.starts.plusDays(d);
        long origin = date.atTime(12, 0).atZone(timetable.zone).toEpochSecond() - 43_200;
        for (int t = 0; t < timetable.trips.length; t++) {
          var trip = timetable.trips[t];
          var key = new Changes.TripDay(t, date);
          if (!timetable.runs(t, date) || changes.cancelled().contains(key) || accessible && !trip.accessible()) continue;
          var delay = changes.delays().get(key);
          int n = trip.stops().length;
          var v = new Vehicle(trip.stops(), new long[n], new long[n], new boolean[n], new boolean[n]);
          for (int i = 0; i < n; i++) {
            v.arrive[i] = origin + trip.arrive()[i] + (delay != null && i > delay.from() ? delay.seconds() : 0);
            v.depart[i] = origin + trip.depart()[i] + (delay != null && i >= delay.from() ? delay.seconds() : 0);
            boolean open = !accessible || timetable.stops[trip.stops()[i]].accessible();
            for (var c : changes.closures()) if (c.stops().get(trip.stops()[i]) && v.depart[i] >= c.from() && v.arrive[i] < c.until()) open = false;
            v.board[i] = open && (trip.flags()[i] & 1) != 0;
            v.alight[i] = open && (trip.flags()[i] & 2) != 0;
          }
          all.add(v);
        }
      }
      return all;
    }
  }

  /** Première arrivée en empruntant au plus k véhicules, pour chaque k, en partant à l'instant start. */
  private static int[] naive(World w, List<World.Vehicle> vehicles, long origin, List<Access> from, List<Access> to, int start, int rides, boolean backwards) {
    var walks = w.timetable.walks;
    int[] ready = new int[w.stops];
    Arrays.fill(ready, NEVER);
    for (var a : from) ready[a.stop()] = Math.min(ready[a.stop()], start + a.seconds());
    int[] result = new int[rides + 1];
    Arrays.fill(result, NEVER);
    for (int k = 1; k <= rides; k++) {
      int[] next = ready.clone();
      result[k] = result[k - 1];
      for (var v : vehicles) {
        for (int b = 0; b < v.stops.length; b++) {
          if (!v.board[b] || v.depart[b] - origin < ready[v.stops[b]]) continue;
          for (int a = b + 1; a < v.stops.length; a++) {
            if (!v.alight[a]) continue;
            int time = (int) (v.arrive[a] - origin);
            for (var t : to) if (t.stop() == v.stops[a]) result[k] = Math.min(result[k], time + t.seconds());
            for (int s = 0; s < w.stops; s++) {
              int walk = s == v.stops[a] ? (walks.change[s] == Raptor.NEVER ? -1 : walks.change[s]) : backwards ? walks.between(s, v.stops[a]) : walks.between(v.stops[a], s);
              if (walk >= 0) next[s] = Math.min(next[s], time + walk);
            }
          }
        }
      }
      ready = next;
    }
    return result;
  }

  private static Set<Option> expected(World w, List<World.Vehicle> vehicles, long origin, List<Access> from, List<Access> to, int time, int window, boolean backwards) {
    // Départs utiles : ceux qui attrapent tout juste un véhicule.
    var starts = new TreeSet<Integer>();
    for (var v : vehicles) for (int i = 0; i < v.stops.length; i++) for (var a : from) if (v.board[i] && a.stop() == v.stops[i]) starts.add((int) (v.depart[i] - origin) - a.seconds());
    var all = new HashSet<Option>();
    for (int start : starts.subSet(time, true, time + window, true)) {
      int[] best = naive(w, vehicles, origin, from, to, start, 4, backwards);
      for (int k = 1; k <= 4; k++) if (best[k] < best[k - 1]) all.add(new Option(start, best[k], k));
    }
    return pareto(all);
  }

  private static World.Vehicle turn(World.Vehicle v) {
    int n = v.stops.length;
    var t = new World.Vehicle(new int[n], new long[n], new long[n], new boolean[n], new boolean[n]);
    for (int i = 0; i < n; i++) {
      t.stops[i] = v.stops[n - 1 - i];
      t.arrive[i] = -v.depart[n - 1 - i];
      t.depart[i] = -v.arrive[n - 1 - i];
      t.board[i] = v.alight[n - 1 - i];
      t.alight[i] = v.board[n - 1 - i];
    }
    return t;
  }

  private static Set<Option> pareto(Set<Option> all) {
    var kept = new HashSet<Option>();
    for (var o : all) if (all.stream().noneMatch(x -> x.beats(o))) kept.add(o);
    return kept;
  }

  private static Set<Option> options(List<Raptor.Found> found) {
    var set = new HashSet<Option>();
    for (var f : found) set.add(new Option(f.depart(), f.arrive(), f.rides().size()));
    assertThat(set).hasSameSizeAs(found);
    return set;
  }

  /** Au bord, l'algorithme peut trouver encore mieux juste hors de la fenêtre : cela remplace l'option attendue. */
  private static void compare(int seed, Set<Option> found, Set<Option> expected, java.util.function.Predicate<Option> inside) {
    var outside = found.stream().filter(inside.negate()).toList();
    expected.removeIf(o -> outside.stream().anyMatch(x -> x.beats(o)));
    assertThat(found.stream().filter(inside).collect(java.util.stream.Collectors.toSet())).as("graine %d", seed).isEqualTo(expected);
  }

  private static List<Access> somewhere(Random random, int stops) {
    var map = new HashMap<Integer, Integer>();
    for (int i = 0; i < 1 + random.nextInt(3); i++) map.put(random.nextInt(stops), random.nextInt(4) * 90);
    return map.entrySet().stream().map((Map.Entry<Integer, Integer> e) -> new Access(e.getKey(), e.getValue())).toList();
  }

  @Test
  void findsExactlyTheBestCompromises() {
    int compared = 0;
    for (int seed = 0; seed < 700; seed++) {
      var random = new Random(seed);
      // Une fois sur trois, la semaine d'un changement d'heure.
      boolean shift = seed % 3 == 0;
      var w = new World(random, ZoneId.of("Europe/Paris"), shift ? LocalDate.of(2026, 3, 28) : MONDAY);
      var date = w.timetable.starts.plusDays(1);
      boolean accessible = seed % 4 == 1;
      var day = new Day(w.timetable, date, accessible, w.changes);
      var vehicles = w.vehicles(accessible);
      for (int trial = 0; trial < 4; trial++) {
        var from = somewhere(random, w.stops);
        var to = somewhere(random, w.stops);
        int time = trial == 3 ? random.nextInt(3600) : 7 * 3600 + random.nextInt(7200);
        int window = 7200;
        var found = Raptor.departing(day, from, to, time, window, 4);
        compare(seed, options(found), expected(w, vehicles, day.origin, from, to, time, window, false), o -> o.depart <= time + window);
        found.forEach(f -> feasible(w, day, f, from, to));

        // « Arriver avant » : la même question dans un monde où le temps recule.
        int until = time + 3600;
        var backwards = Raptor.arriving(day, from, to, until, window, 4);
        var turned = options(backwards).stream().map(o -> new Option(-o.arrive, -o.depart, o.rides)).collect(java.util.stream.Collectors.toSet());
        compare(seed, turned, expected(w, vehicles.stream().map(RaptorTest::turn).toList(), -day.origin, to, from, -until, window, true), o -> o.depart <= window - until);
        backwards.forEach(f -> feasible(w, day, f, from, to));
        compared += found.size() + backwards.size();
      }
    }
    assertThat(compared).isGreaterThan(3000);
  }

  /** L'itinéraire annoncé doit pouvoir être fait pour de vrai, marche et changements compris. */
  private static void feasible(World w, Day day, Raptor.Found f, List<Access> from, List<Access> to) {
    int time = f.depart();
    int at = -1;
    for (var r : f.rides()) {
      int board = r.run().trip.stops()[r.board()];
      int walk = at < 0 ? from.stream().filter(a -> a.stop() == board).findFirst().orElseThrow().seconds() : at == board ? w.timetable.walks.change[at] : w.timetable.walks.between(at, board);
      assertThat(walk).isNotNegative();
      assertThat(time + walk).isLessThanOrEqualTo(r.run().depart(r.board()));
      assertThat(r.alight()).isGreaterThan(r.board());
      time = r.run().arrive(r.alight());
      at = r.run().trip.stops()[r.alight()];
    }
    int last = at;
    assertThat(time + to.stream().filter(a -> a.stop() == last).findFirst().orElseThrow().seconds()).isEqualTo(f.arrive());
  }

  @Test
  void walkingLinksMatchAFullComparison() {
    var random = new Random(5);
    for (double north : new double[] {-33, 0, 48, 69.9}) {
      double[] lat = random.doubles(400, north, north + 0.03).toArray();
      double[] lon = random.doubles(400, 179.9, 179.95).toArray();
      var walks = Walks.build(lat, lon, 400, List.of());
      for (int i = 0; i < 400; i++) for (int j = 0; j < 400; j++) if (i != j) assertThat(walks.between(i, j) >= 0).isEqualTo(Walks.distance(lat[i], lon[i], lat[j], lon[j]) <= 400);
    }
  }
}
