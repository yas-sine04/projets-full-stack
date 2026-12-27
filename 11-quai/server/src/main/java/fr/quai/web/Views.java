package fr.quai.web;

import fr.quai.live.Network;
import fr.quai.live.Network.State;
import fr.quai.plan.Day;
import fr.quai.plan.Planner.Journey;
import fr.quai.plan.Timetable;
import fr.quai.store.Disruptions.Disruption;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.IntStream;

/** Ce que l'API montre. Toutes les heures sont en secondes Unix. */
final class Views {
  private Views() {}

  record Line(String id, String name, String title, String color, String ink, String mode, List<double[]> paths) {}

  /** lines : rangs dans la liste des lignes. */
  record Station(String id, String name, String town, double lat, double lon, int[] lines) {}

  record Atlas(long version, String name, String zone, LocalDate starts, LocalDate ends, List<Line> lines, List<Station> stations) {}

  record Point(String name, double lat, double lon) {}

  record Call(String stop, String station, String name, String platform, double lat, double lon, long arrive, long depart, int late) {}

  /** mode WALK ou RIDE. late : retard au départ, en secondes. */
  record Leg(String mode, long depart, long arrive, Point from, Point to, String line, String headsign, String trip, LocalDate date, int late, List<Call> calls) {}

  record Trajet(long depart, long arrive, int rides, List<Leg> legs) {}

  record Departure(String line, String headsign, String platform, long time, int late, boolean cancelled, String trip, LocalDate date) {}

  record TripRow(String id, String headsign, LocalDate date, long depart, long arrive, List<Call> calls) {}

  record Notice(long id, String kind, String line, String station, String stationName, String trip, String headsign, LocalDate date, Long tripTime, Integer minutes, String fromName, Long starts, Long ends, String message, boolean unknown) {}

  static Atlas map(State state) {
    var t = state.timetable;
    var served = new ArrayList<TreeSet<Integer>>();
    for (int i = 0; i < t.stations.length; i++) served.add(new TreeSet<>());
    for (var trip : t.trips) for (int s : trip.stops()) served.get(t.stops[s].station()).add(trip.line());
    var lines = java.util.Arrays.stream(t.lines).map(l -> new Line(l.id(), l.name(), l.title(), l.color(), l.ink(), l.mode(), l.paths().stream().map(Views::rounded).toList())).toList();
    // Un arrêt que rien ne dessert ne mène nulle part : inutile de le proposer.
    var stations = IntStream.range(0, t.stations.length).filter(i -> !served.get(i).isEmpty())
        .mapToObj(i -> new Station(t.stations[i].id(), t.stations[i].name(), t.stations[i].town(), round(t.stations[i].lat()), round(t.stations[i].lon()), served.get(i).stream().mapToInt(Integer::intValue).toArray())).toList();
    return new Atlas(state.feed, t.name, t.zone.getId(), t.starts, t.ends, lines, stations);
  }

  /** Cinq décimales : un mètre près suffit, et la carte pèse deux fois moins. */
  private static double round(double x) {
    return Math.round(x * 1e5) / 1e5;
  }

  private static double[] rounded(double[] path) {
    return java.util.Arrays.stream(path).map(Views::round).toArray();
  }

  static Trajet journey(Day day, Journey j, Point from, Point to) {
    var t = day.timetable;
    var legs = new ArrayList<Leg>();
    Point here = from;
    long time = day.origin + j.depart();
    int last = -1;
    for (var r : j.rides()) {
      int board = r.run().trip.stops()[r.board()];
      int walk = last < 0 ? j.access() : last == board ? 0 : t.walks.between(last, board);
      if (walk > 0) legs.add(walk(here, point(t, board), time, walk));
      var calls = IntStream.rangeClosed(r.board(), r.alight()).mapToObj(i -> call(day, r.run(), i)).toList();
      last = r.run().trip.stops()[r.alight()];
      here = point(t, last);
      time = day.origin + r.run().arrive(r.alight());
      legs.add(new Leg("RIDE", day.origin + r.run().depart(r.board()), time, point(t, board), here, t.lines[r.run().trip.line()].id(), r.run().trip.headsign(), r.run().trip.id(), r.run().date, r.run().late(r.board()), calls));
    }
    if (j.egress() > 0) legs.add(walk(here, to, time, j.egress()));
    return new Trajet(day.origin + j.depart(), day.origin + j.arrive(), j.rides().size(), legs);
  }

  private static Leg walk(Point from, Point to, long depart, int seconds) {
    return new Leg("WALK", depart, depart + seconds, from, to, null, null, null, null, 0, List.of());
  }

  private static Point point(Timetable t, int stop) {
    var s = t.stops[stop];
    return new Point(s.name(), s.lat(), s.lon());
  }

  private static Call call(Day day, Day.Run run, int i) {
    var s = day.timetable.stops[run.trip.stops()[i]];
    return new Call(s.id(), day.timetable.stations[s.station()].id(), s.name(), s.platform(), s.lat(), s.lon(), day.origin + run.arrive(i), day.origin + run.depart(i), run.late(i));
  }

  static Departure departure(Day day, Day.Departure d) {
    var run = d.run();
    return new Departure(day.timetable.lines[run.trip.line()].id(), run.trip.headsign(), day.timetable.stops[run.trip.stops()[d.call()]].platform(), day.origin + run.depart(d.call()), run.late(d.call()), run.cancelled, run.trip.id(), run.date);
  }

  /** Courses d'une ligne pour un jour de service, à l'heure théorique : la liste où l'agent choisit. */
  static List<TripRow> trips(Timetable t, int line, LocalDate date) {
    long origin = Timetable.origin(date, t.zone);
    return IntStream.range(0, t.trips.length).filter(i -> t.trips[i].line() == line && t.runs(i, date)).mapToObj(i -> {
      var trip = t.trips[i];
      int n = trip.stops().length;
      var calls = IntStream.range(0, n).mapToObj(c -> {
        var s = t.stops[trip.stops()[c]];
        return new Call(s.id(), t.stations[s.station()].id(), s.name(), s.platform(), s.lat(), s.lon(), origin + trip.arrive()[c], origin + trip.depart()[c], 0);
      }).toList();
      return new TripRow(trip.id(), trip.headsign(), date, origin + trip.depart()[0], origin + trip.arrive()[n - 1], calls);
    }).sorted(java.util.Comparator.comparingLong(TripRow::depart).thenComparing(TripRow::id)).toList();
  }

  static Notice notice(Timetable t, Disruption d) {
    int trip = d.trip() == null ? -1 : t.trip(d.trip());
    int station = d.station() == null ? -1 : t.station(d.station());
    int line = trip >= 0 ? t.trips[trip].line() : d.line() == null ? -1 : t.line(d.line());
    boolean unknown = d.trip() != null && (trip < 0 || !t.runs(trip, d.day())) || d.station() != null && station < 0 || d.line() != null && line < 0;
    String from = trip >= 0 && d.fromStop() != null ? t.stops[t.trips[trip].stops()[Network.call(t, trip, d.fromStop())]].name() : null;
    return new Notice(d.id(), d.kind().name(), line < 0 ? null : t.lines[line].id(), station < 0 ? null : d.station(), station < 0 ? null : t.stations[station].name(), d.trip(), trip < 0 ? null : t.trips[trip].headsign(), d.day(),
        trip < 0 ? null : Timetable.origin(d.day(), t.zone) + t.trips[trip].depart()[0], d.minutes(), from, d.starts(), d.ends(), d.message(), unknown);
  }

  static Map<String, Object> object(Object... pairs) {
    var map = new LinkedHashMap<String, Object>();
    for (int i = 0; i < pairs.length; i += 2) map.put((String) pairs[i], pairs[i + 1]);
    return map;
  }
}
