package fr.quai.plan;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;

/**
 * Tout ce qui roule autour d'une date, perturbations comprises, rangé pour la recherche.
 * Contient aussi les courses de la veille encore en route après minuit, et celles du lendemain.
 */
public final class Day {
  private static final Comparator<Run> BY_START = Comparator.comparingInt((Run r) -> r.depart(0)).thenComparingInt(r -> r.arrive(r.size() - 1)).thenComparingInt(Run::index);

  /** Une course, un jour donné. Heures en secondes depuis l'origine du Day. */
  public static final class Run {
    public final Timetable.Trip trip;
    public final LocalDate date;
    public final boolean cancelled;
    private final int index;
    private final int shift;
    private final Changes.Delay delay;

    Run(Timetable.Trip trip, int index, LocalDate date, int shift, Changes.Delay delay, boolean cancelled) {
      this.trip = trip;
      this.index = index;
      this.date = date;
      this.shift = shift;
      this.delay = delay;
      this.cancelled = cancelled;
    }

    int index() {
      return index;
    }

    public int size() {
      return trip.stops().length;
    }

    public int arrive(int call) {
      return trip.arrive()[call] + shift + (delay != null && call > delay.from() ? delay.seconds() : 0);
    }

    public int depart(int call) {
      return trip.depart()[call] + shift + late(call);
    }

    /** Retard au départ, en secondes. */
    public int late(int call) {
      return delay != null && call >= delay.from() ? delay.seconds() : 0;
    }
  }

  /** Courses qui font les mêmes arrêts et ne se doublent jamais. Heures à plat : course × taille + passage. */
  record Pattern(int[] stops, byte[] flags, Run[] runs, int[] arrive, int[] depart) {
    int size() {
      return stops.length;
    }
  }

  /** at[quai] : paires (n° de Pattern, passage). */
  record Net(Pattern[] patterns, int[][] at, Walks walks) {}

  private record Key(int[] stops, byte[] flags) {
    @Override
    public boolean equals(Object o) {
      return o instanceof Key k && Arrays.equals(stops, k.stops) && Arrays.equals(flags, k.flags);
    }

    @Override
    public int hashCode() {
      return 31 * Arrays.hashCode(stops) + Arrays.hashCode(flags);
    }
  }

  public final Timetable timetable;
  public final long origin;
  final Net forward;
  private final List<Run> cancelled = new ArrayList<>();
  private volatile Net mirror;

  public Day(Timetable timetable, LocalDate date, boolean accessible, Changes changes) {
    this.timetable = timetable;
    this.origin = Timetable.origin(date, timetable.zone);
    var groups = new HashMap<Key, List<Run>>();
    for (int d = -timetable.span; d <= 1; d++) {
      var service = date.plusDays(d);
      int shift = (int) (Timetable.origin(service, timetable.zone) - origin);
      for (int i = 0; i < timetable.trips.length; i++) {
        var trip = timetable.trips[i];
        if (accessible && !trip.accessible() || !timetable.runs(i, service)) continue;
        var key = new Changes.TripDay(i, service);
        var run = new Run(trip, i, service, shift, changes.delays().get(key), changes.cancelled().contains(key));
        if (run.arrive(run.size() - 1) < -86_400) continue;
        if (run.cancelled) cancelled.add(run);
        else groups.computeIfAbsent(new Key(trip.stops(), flags(run, accessible, changes)), k -> new ArrayList<>()).add(run);
      }
    }
    var patterns = new ArrayList<Pattern>();
    groups.forEach((key, runs) -> {
      runs.sort(BY_START);
      // Un retard peut faire doubler une course par la suivante : elles sont alors séparées.
      var rows = new ArrayList<List<Run>>();
      for (var run : runs) {
        var row = rows.stream().filter(r -> follows(r.getLast(), run)).findFirst().orElse(null);
        if (row == null) rows.add(row = new ArrayList<>());
        row.add(run);
      }
      for (var row : rows) patterns.add(pattern(key, row));
    });
    forward = net(patterns.toArray(Pattern[]::new), timetable.walks, timetable.stops.length);
  }

  private byte[] flags(Run run, boolean accessible, Changes changes) {
    byte[] flags = run.trip.flags();
    if (!accessible && changes.closures().isEmpty()) return flags;
    var result = flags;
    for (int i = 0; i < flags.length; i++) {
      int stop = run.trip.stops()[i];
      long arrive = origin + run.arrive(i);
      long depart = origin + run.depart(i);
      boolean open = !accessible || timetable.stops[stop].accessible();
      for (var c : changes.closures()) open &= !c.stops().get(stop) || depart < c.from() || arrive >= c.until();
      if (open || flags[i] == 0) continue;
      if (result == flags) result = flags.clone();
      result[i] = 0;
    }
    return result;
  }

  private static boolean follows(Run first, Run second) {
    for (int i = 0; i < first.size(); i++) if (first.arrive(i) > second.arrive(i) || first.depart(i) > second.depart(i)) return false;
    return true;
  }

  private static Pattern pattern(Key key, List<Run> runs) {
    int size = key.stops.length;
    int[] arrive = new int[runs.size() * size];
    int[] depart = new int[runs.size() * size];
    for (int r = 0; r < runs.size(); r++) {
      for (int i = 0; i < size; i++) {
        arrive[r * size + i] = runs.get(r).arrive(i);
        depart[r * size + i] = runs.get(r).depart(i);
      }
    }
    return new Pattern(key.stops, key.flags, runs.toArray(Run[]::new), arrive, depart);
  }

  private static Net net(Pattern[] patterns, Walks walks, int stops) {
    int[] counts = new int[stops];
    for (var p : patterns) for (int s : p.stops) counts[s] += 2;
    int[][] at = new int[stops][];
    for (int s = 0; s < stops; s++) at[s] = new int[counts[s]];
    for (int p = patterns.length - 1; p >= 0; p--) {
      for (int i = patterns[p].size() - 1; i >= 0; i--) {
        int s = patterns[p].stops[i];
        at[s][--counts[s]] = i;
        at[s][--counts[s]] = p;
      }
    }
    return new Net(patterns, at, walks);
  }

  /** Le même réseau, le temps à l'envers : « arriver avant » y devient « partir après ». */
  Net mirror() {
    var net = mirror;
    if (net != null) return net;
    synchronized (this) {
      if (mirror == null) mirror = net(Arrays.stream(forward.patterns).map(Day::reverse).toArray(Pattern[]::new), timetable.walks.reversed(), timetable.stops.length);
      return mirror;
    }
  }

  private static Pattern reverse(Pattern p) {
    int size = p.size();
    int total = p.arrive.length;
    int[] stops = new int[size];
    byte[] flags = new byte[size];
    for (int i = 0; i < size; i++) {
      stops[i] = p.stops[size - 1 - i];
      byte f = p.flags[size - 1 - i];
      flags[i] = (byte) ((f & Timetable.BOARD) << 1 | (f & Timetable.ALIGHT) >> 1);
    }
    var runs = new Run[p.runs.length];
    for (int r = 0; r < runs.length; r++) runs[r] = p.runs[runs.length - 1 - r];
    int[] arrive = new int[total];
    int[] depart = new int[total];
    for (int i = 0; i < total; i++) {
      arrive[i] = -p.depart[total - 1 - i];
      depart[i] = -p.arrive[total - 1 - i];
    }
    return new Pattern(stops, flags, runs, arrive, depart);
  }

  /** Un départ affiché à un arrêt. */
  public record Departure(Run run, int call) {}

  /** Prochains départs d'un ensemble de quais, y compris supprimés. */
  public List<Departure> departures(int[] stops, int from, int limit) {
    var found = new ArrayList<Departure>();
    var here = new java.util.BitSet();
    for (int s : stops) {
      here.set(s);
      int[] at = forward.at[s];
      for (int a = 0; a < at.length; a += 2) {
        var p = forward.patterns[at[a]];
        int call = at[a + 1];
        if (call == p.size() - 1 || (p.flags[call] & Timetable.BOARD) == 0) continue;
        for (int r = Raptor.earliest(p, call, from, p.runs.length), n = 0; r < p.runs.length && n < limit; r++, n++) found.add(new Departure(p.runs[r], call));
      }
    }
    for (var run : cancelled) {
      for (int i = 0; i < run.size() - 1; i++) if (here.get(run.trip.stops()[i]) && (run.trip.flags()[i] & Timetable.BOARD) != 0 && run.depart(i) >= from) found.add(new Departure(run, i));
    }
    found.sort(Comparator.comparingInt((Departure d) -> d.run.depart(d.call)).thenComparingInt(d -> d.run.index));
    return found.size() > limit ? List.copyOf(found.subList(0, limit)) : found;
  }
}
