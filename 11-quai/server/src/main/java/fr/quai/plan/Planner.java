package fr.quai.plan;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;

/** Répond à la question d'un voyageur : d'ici à là, à telle heure. */
public final class Planner {
  private static final int RIDES = 6;
  private static final int WINDOW = 7_200;
  private static final int NEAR = 1_000;
  private static final int STROLL = 2_500;
  private static final int SHOWN = 6;

  private Planner() {}

  /** station >= 0 : un arrêt ; sinon un point sur la carte. */
  public record Place(int station, double lat, double lon) {}

  /** access et egress : marche au début et à la fin, en secondes. */
  public record Journey(int depart, int arrive, int access, int egress, List<Raptor.Ride> rides) {}

  /** stroll : durée à pied de bout en bout, ou -1 si c'est trop loin. */
  public record Answer(List<Journey> journeys, int stroll) {}

  /** time : secondes depuis l'origine du jour. */
  public static Answer plan(Day day, Place from, Place to, int time, boolean arriveBy) {
    double distance = Walks.distance(from.lat, from.lon, to.lat, to.lon);
    int stroll = distance <= STROLL ? Walks.duration(distance) : -1;
    var origins = reach(day.timetable, day.forward.walks(), from);
    var targets = reach(day.timetable, day.mirror().walks(), to);
    var found = search(day, origins, targets, time, WINDOW, arriveBy);
    // Rien dans les deux heures, ou une nuit à attendre en route : regarde plus loin, où partir plus tard peut suffire.
    if (found.isEmpty() || found.stream().anyMatch(Planner::stranded)) found = search(day, origins, targets, time, arriveBy ? 43_200 : 86_400, arriveBy);
    var journeys = new ArrayList<Journey>();
    for (var f : found) {
      var first = f.rides().getFirst();
      var last = f.rides().getLast();
      int access = first.run().depart(first.board()) - f.depart();
      int egress = f.arrive() - last.run().arrive(last.alight());
      if (stroll < 0 || f.arrive() - f.depart() < stroll) journeys.add(new Journey(f.depart(), f.arrive(), access, egress, f.rides()));
    }
    var kept = new ArrayList<>(journeys.stream().filter(j -> journeys.stream().noneMatch(i -> better(i, j))).toList());
    kept.sort(arriveBy ? Comparator.comparingInt(Journey::depart).reversed().thenComparingInt(j -> j.rides.size())
        : Comparator.comparingInt(Journey::arrive).thenComparingInt(j -> j.rides.size()));
    return new Answer(kept.size() > SHOWN ? List.copyOf(kept.subList(0, SHOWN)) : kept, stroll);
  }

  private static List<Raptor.Found> search(Day day, List<Raptor.Access> origins, List<Raptor.Access> targets, int time, int window, boolean arriveBy) {
    return arriveBy ? Raptor.arriving(day, origins, targets, time, window, RIDES) : Raptor.departing(day, origins, targets, time, window, RIDES);
  }

  private static boolean stranded(Raptor.Found f) {
    for (int i = 1; i < f.rides().size(); i++) {
      var before = f.rides().get(i - 1);
      var after = f.rides().get(i);
      if (after.run().depart(after.board()) - before.run().arrive(before.alight()) > 3_600) return true;
    }
    return false;
  }

  /** Chaque changement en plus doit faire gagner au moins trois minutes. */
  private static boolean better(Journey i, Journey j) {
    int saved = j.rides.size() - i.rides.size();
    return saved > 0 && i.depart - j.depart + j.arrive - i.arrive > -180 * saved && i.depart >= j.depart - 180 * saved && i.arrive <= j.arrive + 180 * saved;
  }

  private static List<Raptor.Access> reach(Timetable t, Walks walks, Place place) {
    var reach = new HashMap<Integer, Integer>();
    if (place.station >= 0) {
      for (int s : t.stations[place.station].stops()) {
        reach.put(s, 0);
        for (int w = 0; w < walks.to[s].length; w++) reach.merge(walks.to[s][w], walks.seconds[s][w], Math::min);
      }
    } else {
      for (int s = 0; s < t.stops.length; s++) {
        double distance = Walks.distance(place.lat, place.lon, t.stops[s].lat(), t.stops[s].lon());
        if (distance <= NEAR) reach.put(s, Walks.duration(distance));
      }
    }
    return reach.entrySet().stream().map(e -> new Raptor.Access(e.getKey(), e.getValue())).toList();
  }
}
