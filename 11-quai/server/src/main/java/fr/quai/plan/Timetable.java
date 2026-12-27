package fr.quai.plan;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Les horaires théoriques d'un réseau, en mémoire. Ne change jamais : un nouvel import en crée un autre. */
public final class Timetable {
  public static final int BOARD = 1;
  public static final int ALIGHT = 2;

  /** Point précis où l'on monte : un quai, un poteau. */
  public record Stop(String id, String name, String platform, double lat, double lon, int station, boolean accessible) {}

  /** Ce que les gens appellent un arrêt : tous les quais de même nom, au même endroit. */
  public record Station(String id, String name, String town, double lat, double lon, int[] stops) {}

  /** paths : tracés à dessiner, en suites de latitudes et longitudes. */
  public record Line(String id, String name, String title, String color, String ink, String mode, List<double[]> paths) {}

  /** Heures en secondes depuis « midi moins douze heures », et pouvant dépasser 24 h, comme dans GTFS. */
  public record Trip(String id, int line, String headsign, int service, boolean accessible, int[] stops, int[] arrive, int[] depart, byte[] flags) {}

  public final String name;
  public final ZoneId zone;
  public final LocalDate starts;
  public final LocalDate ends;
  public final Stop[] stops;
  public final Station[] stations;
  public final Line[] lines;
  public final Trip[] trips;
  public final Walks walks;
  /** Jours après le sien pendant lesquels une course peut encore rouler. */
  final int span;
  private final BitSet[] services;
  private final Map<String, Integer> tripIndex = new HashMap<>();
  private final Map<String, Integer> stationIndex = new HashMap<>();
  private final Map<String, Integer> lineIndex = new HashMap<>();

  /** services : pour chaque service, les jours où il roule, comptés depuis starts. */
  public Timetable(String name, ZoneId zone, LocalDate starts, LocalDate ends, Stop[] stops, Station[] stations, Line[] lines, Trip[] trips, BitSet[] services, Walks walks) {
    this.name = name;
    this.zone = zone;
    this.starts = starts;
    this.ends = ends;
    this.stops = stops;
    this.stations = stations;
    this.lines = lines;
    this.trips = trips;
    this.services = services;
    this.walks = walks;
    int last = 0;
    for (int i = 0; i < trips.length; i++) {
      tripIndex.put(trips[i].id(), i);
      last = Math.max(last, trips[i].arrive()[trips[i].arrive().length - 1]);
    }
    span = Math.max(1, last / 86_400);
    for (int i = 0; i < stations.length; i++) stationIndex.put(stations[i].id(), i);
    for (int i = 0; i < lines.length; i++) lineIndex.put(lines[i].id(), i);
  }

  public boolean runs(int trip, LocalDate date) {
    long day = ChronoUnit.DAYS.between(starts, date);
    return day >= 0 && day <= Integer.MAX_VALUE && services[trips[trip].service()].get((int) day);
  }

  /** Index, ou -1. */
  public int trip(String id) {
    return tripIndex.getOrDefault(id, -1);
  }

  public int station(String id) {
    return stationIndex.getOrDefault(id, -1);
  }

  public int line(String id) {
    return lineIndex.getOrDefault(id, -1);
  }

  /** Origine des heures d'un jour : midi moins douze heures, et non minuit, pour tomber juste aux changements d'heure. */
  public static long origin(LocalDate date, ZoneId zone) {
    return date.atTime(12, 0).atZone(zone).toEpochSecond() - 43_200;
  }
}
