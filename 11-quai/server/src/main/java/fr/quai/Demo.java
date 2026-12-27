package fr.quai;

import fr.quai.gtfs.GtfsReader;
import fr.quai.store.Accounts;
import fr.quai.store.Disruptions;
import fr.quai.store.Disruptions.Disruption;
import fr.quai.store.Disruptions.Kind;
import fr.quai.store.Feeds;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.IntStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Une ville imaginaire, Port-Lumen : son réseau, écrit au format GTFS comme un vrai, et quelques perturbations. */
public final class Demo {
  private static final ZoneId ZONE = ZoneId.of("Europe/Paris");
  private static final double LAT = 46.9;
  private static final double LON = -2.6;

  /** Position en kilomètres depuis le centre. */
  private static final Map<String, double[]> PLACES = new LinkedHashMap<>();

  /** speed en km/h ; every : minutes entre deux départs en semaine. */
  private record Route(String id, String name, int type, String color, double speed, int every, int from, int to, String service, List<String> stops) {}

  private static final List<Route> ROUTES;

  static {
    Object[][] places = {{"Grand Large", -5.0, .5}, {"Docks", -3.6, .3}, {"Arsenal", -2.2, .2}, {"Hôtel de Ville", -1.0, 0.}, {"Gare Centrale", 0., -.3}, {"Université", 1.4, -.2}, {"Parc des Sources", 2.7, .4}, {"Hôpital Nord", 3.8, 1.2}, {"Les Vergers", 5., 2.},
        {"Plateau", -.6, 4.}, {"Observatoire", -.4, 2.9}, {"Musée", -.7, 1.8}, {"Halles", -.9, .9}, {"Théâtre", -.9, -1.1}, {"Stade", -.3, -2.2}, {"Bois Joli", .4, -3.2}, {"Aéroport", .8, -4.6},
        {"Plage", -5.2, -1.6}, {"Phare", -4.2, -1.4}, {"Marché aux Poissons", -3., -1.1}, {"Jardin Botanique", .9, .9}, {"Moulin", 1.6, 1.9}, {"Cité des Sciences", 2.4, 3.}, {"Filature", -3., 1.3}, {"Campus Sud", 2.2, -1.4}, {"Technopole", 3.4, -2.3},
        {"Écoles", 1., 3.6}, {"Zone Est", 5.3, .3}, {"Cap Vert", -4.4, 2.}, {"Salines", -3.4, -2.7}, {"Île aux Moines", -6.4, -.6}};
    for (var p : places) PLACES.put((String) p[0], new double[] {(double) p[1], (double) p[2]});
    ROUTES = List.of(
        new Route("A", "A", 1, "0B6E4F", 32, 4, 330, 1470, "", List.of("Grand Large", "Docks", "Arsenal", "Hôtel de Ville", "Gare Centrale", "Université", "Parc des Sources", "Hôpital Nord", "Les Vergers")),
        new Route("B", "B", 1, "C2185B", 32, 5, 330, 1470, "", List.of("Plateau", "Observatoire", "Musée", "Halles", "Hôtel de Ville", "Théâtre", "Stade", "Bois Joli", "Aéroport")),
        new Route("T1", "T1", 0, "1565C0", 21, 8, 320, 1450, "", List.of("Plage", "Phare", "Marché aux Poissons", "Théâtre", "Gare Centrale", "Jardin Botanique", "Moulin", "Cité des Sciences")),
        new Route("T2", "T2", 0, "E65100", 21, 9, 320, 1450, "", List.of("Docks", "Filature", "Halles", "Jardin Botanique", "Université", "Campus Sud", "Technopole")),
        new Route("10", "10", 3, "6A4C93", 18, 15, 345, 1330, "", List.of("Plateau", "Écoles", "Cité des Sciences", "Hôpital Nord", "Zone Est", "Technopole")),
        new Route("12", "12", 3, "00838F", 18, 15, 345, 1330, "", List.of("Grand Large", "Cap Vert", "Filature", "Musée", "Moulin", "Parc des Sources", "Zone Est")),
        new Route("14", "14", 3, "8D6E00", 18, 20, 345, 1290, "", List.of("Phare", "Salines", "Stade", "Campus Sud", "Université")),
        new Route("F", "Navette", 4, "37474F", 14, 30, 420, 1260, "", List.of("Grand Large", "Île aux Moines", "Plage")),
        // Départs après minuit, notés 24:40 et au-delà : ils appartiennent à la soirée précédente.
        new Route("N", "N", 3, "1A237E", 24, 30, 1480, 1700, "NUIT", List.of("Aéroport", "Stade", "Gare Centrale", "Hôtel de Ville", "Docks", "Grand Large")));
  }

  private Demo() {}

  static void install(Accounts accounts, Feeds feeds, Disruptions disruptions) throws IOException {
    if (!accounts.create("demo@demo.test", "Camille", "demo-quai-2026")) return;
    accounts.create("alex@demo.test", "Alex", "demo-quai-2026");
    var today = LocalDate.now(ZONE);
    var file = Files.createTempFile("quai-demo", ".zip");
    try {
      write(file, today.minusDays(7), today.plusYears(1));
      feeds.activate(feeds.add(file));
      var t = GtfsReader.read(file).timetable();
      long now = ZonedDateTime.now(ZONE).toEpochSecond();
      disruptions.add(new Disruption(0, Kind.CLOSE, null, null, null, null, "Moulin", null, now - 3_600, now + 5 * 86_400, "Travaux sur la voie. Reportez-vous sur Jardin Botanique."));
      disruptions.add(new Disruption(0, Kind.INFO, null, null, null, null, null, "F", now - 3_600, now + 3 * 86_400, "Mer agitée : la navette peut être supprimée au dernier moment."));
      // Les prochains tramways T2 : un en retard, un supprimé.
      long origin = fr.quai.plan.Timetable.origin(today, ZONE);
      var next = IntStream.range(0, t.trips.length).filter(i -> t.lines[t.trips[i].line()].id().equals("T2") && t.runs(i, today) && origin + t.trips[i].depart()[0] > now).boxed()
          .sorted(java.util.Comparator.comparingInt(i -> t.trips[i].depart()[0])).limit(3).toList();
      if (next.size() == 3) {
        disruptions.add(new Disruption(0, Kind.DELAY, t.trips[next.get(0)].id(), today, 7, null, null, null, null, null, "Affluence"));
        disruptions.add(new Disruption(0, Kind.CANCEL, t.trips[next.get(2)].id(), today, null, null, null, null, null, null, "Panne de véhicule"));
      }
    } finally {
      Files.delete(file);
    }
  }

  /** Écrit l'archive GTFS du réseau. */
  public static void write(Path path, LocalDate from, LocalDate to) throws IOException {
    var files = new LinkedHashMap<String, StringBuilder>();
    files.put("agency.txt", new StringBuilder("agency_id,agency_name,agency_url,agency_timezone\n1,Transports de Port-Lumen,https://exemple.test,Europe/Paris\n"));
    var stops = new StringBuilder("stop_id,stop_name,stop_lat,stop_lon,location_type,parent_station,wheelchair_boarding,platform_code\n");
    var routes = new StringBuilder("route_id,agency_id,route_short_name,route_long_name,route_type,route_color,route_text_color\n");
    var trips = new StringBuilder("route_id,service_id,trip_id,trip_headsign,wheelchair_accessible\n");
    var times = new StringBuilder("trip_id,arrival_time,departure_time,stop_id,stop_sequence\n");
    PLACES.forEach((name, p) -> stops.append(String.format(Locale.ROOT, "%s,%s,%.6f,%.6f,1,,1,%n", name, name, LAT + p[1] / 111.2, LON + p[0] / (111.2 * Math.cos(Math.toRadians(LAT))))));
    var platforms = new LinkedHashSet<String>();
    for (var r : ROUTES) {
      routes.append(r.id).append(",1,").append(r.name).append(',').append(r.stops.getFirst()).append(" – ").append(r.stops.getLast()).append(',').append(r.type).append(',').append(r.color).append(",FFFFFF\n");
      for (int way = 0; way < 2; way++) {
        var line = way == 0 ? r.stops : r.stops.reversed();
        for (var name : line) {
          var id = name + "/" + r.id + "/" + way;
          double[] p = PLACES.get(name);
          double shift = (ROUTES.indexOf(r) * 2 + way) * 12 / 111_200d;
          // La station Arsenal, ancienne, n'a pas d'ascenseur.
          if (platforms.add(id)) stops.append(String.format(Locale.ROOT, "%s,%s,%.6f,%.6f,0,%s,%d,%s%n", id, name, LAT + p[1] / 111.2 + shift, LON + p[0] / (111.2 * Math.cos(Math.toRadians(LAT))), name, name.equals("Arsenal") ? 2 : 1, r.type < 2 ? "" + (way + 1) : ""));
        }
        for (var service : r.service.isEmpty() ? List.of("SEMAINE", "WEEKEND") : List.of(r.service)) {
          int every = service.equals("WEEKEND") ? r.every * 2 : r.every;
          for (int start = r.from + way * every / 2, n = 0; start <= r.to; start += every, n++) {
            var id = r.id + "-" + service.charAt(0) + way + "-" + n;
            trips.append(r.id).append(',').append(service).append(',').append(id).append(',').append(line.getLast()).append(",1\n");
            double time = start * 60;
            for (int i = 0; i < line.size(); i++) {
              if (i > 0) time += Math.hypot(PLACES.get(line.get(i))[0] - PLACES.get(line.get(i - 1))[0], PLACES.get(line.get(i))[1] - PLACES.get(line.get(i - 1))[1]) * 1.1 / r.speed * 3600;
              int arrive = (int) time;
              times.append(id).append(',').append(clock(arrive)).append(',').append(clock(arrive + (i == 0 ? 0 : 25))).append(',').append(line.get(i)).append('/').append(r.id).append('/').append(way).append(',').append(i + 1).append('\n');
              time += i == 0 ? 0 : 25;
            }
          }
        }
      }
    }
    files.put("stops.txt", stops);
    files.put("routes.txt", routes);
    files.put("trips.txt", trips);
    files.put("stop_times.txt", times);
    var span = from.format(DateTimeFormatter.BASIC_ISO_DATE) + "," + to.format(DateTimeFormatter.BASIC_ISO_DATE) + "\n";
    files.put("calendar.txt", new StringBuilder("service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date\nSEMAINE,1,1,1,1,1,0,0," + span + "WEEKEND,0,0,0,0,0,1,1," + span + "NUIT,0,0,0,1,1,1,0," + span));
    try (var zip = new ZipOutputStream(Files.newOutputStream(path))) {
      for (var file : files.entrySet()) {
        zip.putNextEntry(new ZipEntry(file.getKey()));
        zip.write(file.getValue().toString().getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
      }
    }
  }

  private static String clock(int seconds) {
    return String.format(Locale.ROOT, "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60);
  }
}
