package fr.quai.gtfs;

import fr.quai.plan.Timetable;
import fr.quai.plan.Timetable.Line;
import fr.quai.plan.Timetable.Station;
import fr.quai.plan.Timetable.Stop;
import fr.quai.plan.Timetable.Trip;
import fr.quai.plan.Walks;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipFile;

/**
 * Lit un fichier GTFS, le format public des horaires de transport (gtfs.org).
 * Les vrais fichiers ont souvent des défauts : une ligne fautive est écartée et signalée, le reste sert quand même.
 */
public final class GtfsReader {
  /** Défaut rencontré. count : nombre de lignes concernées, line : la première. */
  public record Warning(String file, int line, String message, int count) {}

  public record Result(Timetable timetable, List<Warning> warnings) {}

  private static final long LARGEST = 3_000_000_000L;
  private static final int MOST_CALLS = 15_000_000;
  private static final int WALK = 400;
  private static final int MISSING = Integer.MIN_VALUE;

  private final ZipFile zip;
  private final Map<String, Warning> warnings = new java.util.LinkedHashMap<>();
  private long left = LARGEST;
  private String file;

  private GtfsReader(ZipFile zip) {
    this.zip = zip;
  }

  public static Result read(Path path) {
    try (var zip = new ZipFile(path.toFile())) {
      var reader = new GtfsReader(zip);
      var timetable = reader.build();
      return new Result(timetable, List.copyOf(reader.warnings.values()));
    } catch (java.util.zip.ZipException e) {
      throw new GtfsException("Ce fichier n'est pas une archive zip lisible.");
    } catch (IOException | IllegalArgumentException e) {
      throw new GtfsException("Archive abîmée : lecture impossible.");
    }
  }

  private record Raw(String id, String name, String platform, String town, double lat, double lon, String parent, String access, int type) {}

  private Timetable build() throws IOException {
    var zone = ZoneId.of("UTC");
    var name = "";
    var agency = open("agency.txt", true, "agency_timezone");
    if (agency.next()) {
      name = agency.get(agency.column("agency_name"));
      try {
        zone = ZoneId.of(agency.get(agency.column("agency_timezone")));
      } catch (DateTimeException e) {
        throw new GtfsException("agency.txt : fuseau horaire inconnu « " + agency.get(agency.column("agency_timezone")) + " ».");
      }
    } else throw new GtfsException("agency.txt est vide.");

    var stopIndex = new HashMap<String, Integer>();
    var stations = new ArrayList<Station>();
    var stops = stops(stopIndex, stations);
    var lineIndex = new HashMap<String, Integer>();
    var lines = lines(lineIndex);

    var serviceIndex = new HashMap<String, Integer>();
    var services = new ArrayList<BitSet>();
    var starts = services(serviceIndex, services);

    var shapes = new ArrayList<Map<String, Integer>>();
    for (int i = 0; i < lines.size(); i++) shapes.add(new HashMap<>());
    var trips = trips(stopIndex, lineIndex, serviceIndex, shapes);
    if (trips.isEmpty()) throw new GtfsException("Aucune course utilisable dans ce fichier.");
    trips = frequencies(trips);

    int last = trips.stream().mapToInt(t -> services.get(t.service()).length()).max().orElse(0) - 1;
    if (last < 0) throw new GtfsException("Aucune course ne roule : le calendrier est vide.");
    int first = trips.stream().mapToInt(t -> services.get(t.service()).nextSetBit(0)).filter(d -> d >= 0).min().orElse(0);
    draw(lines, trips, stops, shapes);

    double[] lat = Arrays.stream(stops).mapToDouble(Stop::lat).toArray();
    double[] lon = Arrays.stream(stops).mapToDouble(Stop::lon).toArray();
    var walks = Walks.build(lat, lon, WALK, transfers(stopIndex));
    var moved = services.stream().map(b -> b.get(first, Math.max(first, b.length()))).toArray(BitSet[]::new);
    return new Timetable(name, zone, starts.plusDays(first), starts.plusDays(last), stops, stations.toArray(Station[]::new), lines.toArray(Line[]::new), trips.toArray(Trip[]::new), moved, walks);
  }

  private Stop[] stops(Map<String, Integer> index, List<Station> stations) throws IOException {
    var csv = open("stops.txt", true, "stop_id");
    int id = csv.column("stop_id"), name = csv.column("stop_name"), platform = csv.column("platform_code"), town = csv.column("stop_desc"), lat = csv.column("stop_lat"), lon = csv.column("stop_lon"),
        type = csv.column("location_type"), parent = csv.column("parent_station"), access = csv.column("wheelchair_boarding");
    var raws = new HashMap<String, Raw>();
    var boarding = new ArrayList<Raw>();
    while (csv.next()) {
      int kind = number(csv.get(type), 0);
      if (kind > 1) continue;
      double y = decimal(csv.get(lat)), x = decimal(csv.get(lon));
      if (csv.get(id).isEmpty() || !(Math.abs(y) <= 90) || !(Math.abs(x) <= 180) || y == 0 && x == 0) {
        warn(csv, "Arrêt sans identifiant ou sans position : ignoré.");
        continue;
      }
      var raw = new Raw(csv.get(id), csv.get(name).isEmpty() ? csv.get(id) : csv.get(name), csv.get(platform), csv.get(town), y, x, csv.get(parent), csv.get(access), kind);
      if (raws.putIfAbsent(raw.id, raw) != null) warn(csv, "Identifiant d'arrêt déjà utilisé : ligne ignorée.");
      else if (kind == 0) boarding.add(raw);
    }
    // Un arrêt, pour les gens : tous les quais qui portent le même nom, au même endroit, bus et métro confondus.
    var groups = new ArrayList<List<Raw>>();
    var byHead = new HashMap<String, List<Raw>>();
    var byName = new HashMap<String, List<Raw>>();
    var groupOf = new HashMap<Raw, List<Raw>>();
    for (var raw : boarding) {
      var head = raws.getOrDefault(raw.parent, raw);
      var group = byHead.get(head.id);
      if (group == null) {
        for (var other : byName.getOrDefault(head.name, List.of())) if (group == null && Walks.distance(head.lat, head.lon, other.lat, other.lon) < 300) group = groupOf.get(other);
        if (group == null) groups.add(group = new ArrayList<>());
        byHead.put(head.id, group);
        byName.computeIfAbsent(head.name, k -> new ArrayList<>()).add(head);
        groupOf.put(head, group);
      }
      group.add(raw);
    }
    var stops = new ArrayList<Stop>();
    for (var group : groups) {
      var head = raws.getOrDefault(group.getFirst().parent, group.getFirst());
      int[] members = new int[group.size()];
      for (int i = 0; i < members.length; i++) {
        var raw = group.get(i);
        members[i] = stops.size();
        index.put(raw.id, members[i]);
        var accessible = raw.access.isEmpty() || raw.access.equals("0") ? raws.getOrDefault(raw.parent, raw).access : raw.access;
        stops.add(new Stop(raw.id, raw.name, raw.platform, raw.lat, raw.lon, stations.size(), accessible.equals("1")));
      }
      stations.add(new Station(head.id, head.name, head.town, group.stream().mapToDouble(Raw::lat).average().orElseThrow(), group.stream().mapToDouble(Raw::lon).average().orElseThrow(), members));
    }
    if (stops.isEmpty()) throw new GtfsException("stops.txt ne contient aucun arrêt utilisable.");
    return stops.toArray(Stop[]::new);
  }

  private List<Line> lines(Map<String, Integer> index) throws IOException {
    var csv = open("routes.txt", true, "route_id");
    int id = csv.column("route_id"), name = csv.column("route_short_name"), title = csv.column("route_long_name"), type = csv.column("route_type"), color = csv.column("route_color"), ink = csv.column("route_text_color");
    var lines = new ArrayList<Line>();
    while (csv.next()) {
      var key = csv.get(id);
      if (key.isEmpty() || index.putIfAbsent(key, lines.size()) != null) {
        warn(csv, "Ligne sans identifiant, ou en double : ignorée.");
        continue;
      }
      var label = csv.get(name).isEmpty() ? csv.get(title).isEmpty() ? key : csv.get(title) : csv.get(name);
      var back = csv.get(color).matches("[0-9A-Fa-f]{6}") ? csv.get(color) : "3A3A3A";
      lines.add(new Line(key, label, csv.get(title), back.toUpperCase(), ink(back, csv.get(ink)), mode(number(csv.get(type), 3)), new ArrayList<>()));
    }
    return lines;
  }

  /** Couleur du texte demandée si elle se lit sur le fond, sinon noir ou blanc. */
  static String ink(String back, String wanted) {
    if (wanted.matches("[0-9A-Fa-f]{6}") && contrast(back, wanted) >= 4.5) return wanted.toUpperCase();
    return contrast(back, "FFFFFF") >= contrast(back, "000000") ? "FFFFFF" : "000000";
  }

  private static double contrast(String a, String b) {
    double x = light(a), y = light(b);
    return (Math.max(x, y) + 0.05) / (Math.min(x, y) + 0.05);
  }

  private static double light(String color) {
    double sum = 0;
    double[] weights = {0.2126, 0.7152, 0.0722};
    for (int i = 0; i < 3; i++) {
      double c = Integer.parseInt(color.substring(2 * i, 2 * i + 2), 16) / 255d;
      sum += weights[i] * (c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4));
    }
    return sum;
  }

  /** Types de base, et types étendus groupés par centaines. */
  private static String mode(int type) {
    return switch (type >= 100 ? type / 100 * 100 : type) {
      case 0, 900 -> "TRAM";
      case 1, 400, 500, 600 -> "METRO";
      case 2, 100, 300 -> "TRAIN";
      case 4, 1000, 1200 -> "BATEAU";
      case 5, 6, 7, 1300, 1400 -> "CABLE";
      default -> "BUS";
    };
  }

  /** Remplit les jours de chaque service, comptés depuis la date rendue. */
  private LocalDate services(Map<String, Integer> index, List<BitSet> services) throws IOException {
    record Span(int service, LocalDate from, LocalDate to, int days) {}
    record Single(int service, LocalDate date, boolean added) {}
    var spans = new ArrayList<Span>();
    var singles = new ArrayList<Single>();
    if (zip.getEntry("calendar.txt") == null && zip.getEntry("calendar_dates.txt") == null) throw new GtfsException("Il manque calendar.txt ou calendar_dates.txt dans l'archive.");
    var csv = open("calendar.txt", false, "service_id", "start_date", "end_date");
    if (csv != null) {
      String[] names = {"monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday"};
      int[] columns = Arrays.stream(names).mapToInt(csv::column).toArray();
      while (csv.next()) {
        var from = date(csv.get(csv.column("start_date")));
        var to = date(csv.get(csv.column("end_date")));
        if (from == null || to == null || to.isBefore(from) || ChronoUnit.DAYS.between(from, to) > 3_700) {
          warn(csv, "Dates de service illisibles, inversées, ou sur plus de dix ans : service ignoré.");
          continue;
        }
        int days = 0;
        for (int i = 0; i < 7; i++) if (csv.get(columns[i]).equals("1")) days |= 1 << i;
        spans.add(new Span(service(index, services, csv.get(csv.column("service_id"))), from, to, days));
      }
    }
    csv = open("calendar_dates.txt", false, "service_id", "date", "exception_type");
    if (csv != null) {
      while (csv.next()) {
        var date = date(csv.get(csv.column("date")));
        if (date == null) warn(csv, "Date illisible : ligne ignorée.");
        else singles.add(new Single(service(index, services, csv.get(csv.column("service_id"))), date, csv.get(csv.column("exception_type")).equals("1")));
      }
    }
    var first = java.util.stream.Stream.concat(spans.stream().map(Span::from), singles.stream().filter(Single::added).map(Single::date)).min(Comparator.naturalOrder())
        .orElseThrow(() -> new GtfsException("Aucune course ne roule : le calendrier est vide."));
    for (var s : spans) {
      for (var d = s.from; !d.isAfter(s.to); d = d.plusDays(1)) if ((s.days >> d.getDayOfWeek().getValue() - 1 & 1) == 1) services.get(s.service).set((int) ChronoUnit.DAYS.between(first, d));
    }
    for (var s : singles) {
      long day = ChronoUnit.DAYS.between(first, s.date);
      if (day >= 0 && day < 36_500) services.get(s.service).set((int) day, s.added);
    }
    return first;
  }

  private static int service(Map<String, Integer> index, List<BitSet> services, String id) {
    return index.computeIfAbsent(id, k -> {
      services.add(new BitSet());
      return services.size() - 1;
    });
  }

  private List<Trip> trips(Map<String, Integer> stopIndex, Map<String, Integer> lineIndex, Map<String, Integer> serviceIndex, List<Map<String, Integer>> shapes) throws IOException {
    record Head(String id, int line, String headsign, int service, boolean accessible) {}
    var heads = new ArrayList<Head>();
    var index = new HashMap<String, Integer>();
    var words = new HashMap<String, String>();
    var csv = open("trips.txt", true, "trip_id", "route_id", "service_id");
    int id = csv.column("trip_id"), route = csv.column("route_id"), service = csv.column("service_id"), sign = csv.column("trip_headsign"), access = csv.column("wheelchair_accessible"), shape = csv.column("shape_id");
    while (csv.next()) {
      var line = lineIndex.get(csv.get(route));
      var calendar = serviceIndex.get(csv.get(service));
      if (line == null || calendar == null) {
        warn(csv, line == null ? "Course d'une ligne inconnue : ignorée." : "Course sans calendrier : ignorée.");
        continue;
      }
      if (index.putIfAbsent(csv.get(id), heads.size()) != null) {
        warn(csv, "Identifiant de course déjà utilisé : ligne ignorée.");
        continue;
      }
      heads.add(new Head(csv.get(id), line, words.computeIfAbsent(csv.get(sign), s -> s), calendar, csv.get(access).equals("1")));
      if (!csv.get(shape).isEmpty()) shapes.get(line).merge(csv.get(shape), 1, Integer::sum);
    }

    csv = open("stop_times.txt", true, "trip_id", "stop_id", "stop_sequence");
    int trip = csv.column("trip_id"), stop = csv.column("stop_id"), order = csv.column("stop_sequence"), arrive = csv.column("arrival_time"), depart = csv.column("departure_time"), pick = csv.column("pickup_type"), drop = csv.column("drop_off_type");
    // Colonnes plutôt qu'objets : un grand réseau compte des millions de passages.
    int[][] calls = new int[6][1 << 16];
    int count = 0;
    while (csv.next()) {
      var t = index.get(csv.get(trip));
      var s = stopIndex.get(csv.get(stop));
      int position = number(csv.get(order), -1);
      if (t == null || s == null || position < 0) {
        if (t == null) warn(csv, "Passage d'une course inconnue ou ignorée.");
        else warn(csv, s == null ? "Passage à un arrêt inconnu : ignoré." : "Rang du passage illisible : ignoré.");
        continue;
      }
      if (count == MOST_CALLS) throw new GtfsException("Plus de 15 millions de passages : ce réseau est trop grand pour ce serveur.");
      if (count == calls[0].length) for (int i = 0; i < calls.length; i++) calls[i] = Arrays.copyOf(calls[i], count * 2);
      int a = time(csv.get(arrive)), d = time(csv.get(depart));
      calls[0][count] = t;
      calls[1][count] = position;
      calls[2][count] = s;
      calls[3][count] = a == MISSING ? d : a;
      calls[4][count] = d == MISSING ? a : d;
      calls[5][count] = (csv.get(pick).equals("1") ? 0 : Timetable.BOARD) | (csv.get(drop).equals("1") ? 0 : Timetable.ALIGHT);
      count++;
    }

    // Regroupe par course, puis remet chaque course dans l'ordre.
    int[] begin = new int[heads.size() + 1];
    for (int i = 0; i < count; i++) begin[calls[0][i] + 1]++;
    for (int i = 0; i < heads.size(); i++) begin[i + 1] += begin[i];
    int[] fill = begin.clone();
    var rows = new long[count];
    for (int i = 0; i < count; i++) rows[fill[calls[0][i]]++] = (long) calls[1][i] << 32 | i;
    var result = new ArrayList<Trip>(heads.size());
    var paths = new HashMap<List<Integer>, int[]>();
    var kinds = new HashMap<String, byte[]>();
    for (int t = 0; t < heads.size(); t++) {
      var head = heads.get(t);
      int size = begin[t + 1] - begin[t];
      Arrays.sort(rows, begin[t], begin[t + 1]);
      int[] at = new int[size], in = new int[size], out = new int[size];
      byte[] flags = new byte[size];
      for (int i = 0; i < size; i++) {
        int row = (int) rows[begin[t] + i];
        at[i] = calls[2][row];
        in[i] = calls[3][row];
        out[i] = calls[4][row];
        flags[i] = (byte) calls[5][row];
      }
      if (size < 2 || !complete(in, out)) {
        warn("stop_times.txt", 0, size < 2 ? "Course de moins de deux passages : ignorée." : "Course dont les heures manquent ou reculent : ignorée.");
        continue;
      }
      // Beaucoup de courses font les mêmes arrêts : elles partagent la même liste.
      at = paths.computeIfAbsent(Arrays.stream(at).boxed().toList(), k -> k.stream().mapToInt(Integer::intValue).toArray());
      flags = kinds.merge(Arrays.toString(flags), flags, (old, same) -> old);
      result.add(new Trip(head.id, head.line, head.headsign, head.service, head.accessible, at, in, out, flags));
    }
    return result;
  }

  /** Complète les heures absentes entre deux heures connues. Faux si c'est impossible ou si le temps recule. */
  static boolean complete(int[] arrive, int[] depart) {
    int size = arrive.length;
    if (arrive[0] == MISSING || arrive[size - 1] == MISSING) return false;
    for (int i = 1, known = 0; i < size; i++) {
      if (arrive[i] == MISSING) continue;
      for (int j = known + 1; j < i; j++) arrive[j] = depart[j] = depart[known] + (int) ((long) (arrive[i] - depart[known]) * (j - known) / (i - known));
      known = i;
    }
    for (int i = 0; i < size; i++) if (depart[i] < arrive[i] || i > 0 && arrive[i] < depart[i - 1]) return false;
    return true;
  }

  /** « Toutes les 10 minutes de 6 h à 9 h » devient autant de courses. */
  private List<Trip> frequencies(List<Trip> trips) throws IOException {
    var csv = open("frequencies.txt", false, "trip_id", "start_time", "end_time", "headway_secs");
    if (csv == null) return trips;
    var index = new HashMap<String, Integer>();
    for (int i = 0; i < trips.size(); i++) index.put(trips.get(i).id(), i);
    var models = new BitSet();
    var result = new ArrayList<Trip>();
    while (csv.next()) {
      var model = index.get(csv.get(csv.column("trip_id")));
      int from = time(csv.get(csv.column("start_time"))), to = time(csv.get(csv.column("end_time"))), every = number(csv.get(csv.column("headway_secs")), 0);
      if (model == null || from == MISSING || to == MISSING || every < 10) {
        warn(csv, "Fréquence illisible ou d'une course inconnue : ignorée.");
        continue;
      }
      models.set(model);
      var t = trips.get(model);
      for (int start = from; start < to; start += every) {
        int shift = start - t.depart()[0];
        result.add(new Trip(t.id() + "@" + start, t.line(), t.headsign(), t.service(), t.accessible(), t.stops(), Arrays.stream(t.arrive()).map(x -> x + shift).toArray(), Arrays.stream(t.depart()).map(x -> x + shift).toArray(), t.flags()));
        if (result.size() > 2_000_000) throw new GtfsException("frequencies.txt décrit plus de deux millions de courses.");
      }
    }
    for (int i = 0; i < trips.size(); i++) if (!models.get(i)) result.add(trips.get(i));
    return result;
  }

  private List<Walks.Rule> transfers(Map<String, Integer> stopIndex) throws IOException {
    var csv = open("transfers.txt", false, "from_stop_id", "to_stop_id");
    var rules = new ArrayList<Walks.Rule>();
    if (csv == null) return rules;
    while (csv.next()) {
      // Les règles propres à une ligne ou à une course sont plus fines que ce modèle : laissées de côté.
      if (!csv.get(csv.column("from_route_id")).isEmpty() || !csv.get(csv.column("from_trip_id")).isEmpty()) continue;
      var from = stopIndex.get(csv.get(csv.column("from_stop_id")));
      var to = stopIndex.get(csv.get(csv.column("to_stop_id")));
      var type = csv.get(csv.column("transfer_type"));
      if (from == null || to == null) continue;
      if (type.equals("2")) rules.add(new Walks.Rule(from, to, Math.clamp(number(csv.get(csv.column("min_transfer_time")), 120), 0, 86_400)));
      if (type.equals("3")) rules.add(new Walks.Rule(from, to, -1));
    }
    return rules;
  }

  /** Tracés à dessiner : les deux plus empruntés de chaque ligne, ou une ligne brisée entre arrêts. */
  private void draw(List<Line> lines, List<Trip> trips, Stop[] stops, List<Map<String, Integer>> shapes) throws IOException {
    var wanted = new HashMap<String, List<double[]>>();
    var owners = new HashMap<String, Integer>();
    for (int i = 0; i < shapes.size(); i++) {
      int line = i;
      shapes.get(i).entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey())).limit(2).forEach(e -> {
        wanted.put(e.getKey(), new ArrayList<>());
        owners.put(e.getKey(), line);
      });
    }
    var csv = open("shapes.txt", false, "shape_id", "shape_pt_lat", "shape_pt_lon", "shape_pt_sequence");
    if (csv != null) {
      int id = csv.column("shape_id"), lat = csv.column("shape_pt_lat"), lon = csv.column("shape_pt_lon"), order = csv.column("shape_pt_sequence");
      while (csv.next()) {
        var points = wanted.get(csv.get(id));
        if (points == null) continue;
        double y = decimal(csv.get(lat)), x = decimal(csv.get(lon));
        if (Math.abs(y) <= 90 && Math.abs(x) <= 180) points.add(new double[] {number(csv.get(order), 0), y, x});
      }
      wanted.forEach((shape, points) -> {
        points.sort(Comparator.comparingDouble(p -> p[0]));
        if (points.size() > 1) lines.get(owners.get(shape)).paths().add(Shapes.simplify(points));
      });
    }
    var longest = new HashMap<Integer, int[]>();
    for (var t : trips) if (lines.get(t.line()).paths().isEmpty()) longest.merge(t.line(), t.stops(), (a, b) -> b.length > a.length ? b : a);
    longest.forEach((line, path) -> lines.get(line).paths().add(Arrays.stream(path).boxed().flatMapToDouble(s -> java.util.stream.DoubleStream.of(stops[s].lat(), stops[s].lon())).toArray()));
  }

  // Lecture des fichiers et des valeurs

  private Csv open(String name, boolean required, String... columns) throws IOException {
    var entry = zip.getEntry(name);
    file = name;
    if (entry == null) {
      if (required) throw new GtfsException("Il manque " + name + " à la racine de l'archive.");
      return null;
    }
    var csv = new Csv(new Limited(zip.getInputStream(entry)));
    for (var column : columns) if (csv.column(column) < 0) throw new GtfsException(name + " : il manque la colonne « " + column + " ».");
    return csv;
  }

  /** Une petite archive peut en cacher une immense : compte ce qui est vraiment lu. */
  private final class Limited extends FilterInputStream {
    Limited(InputStream in) {
      super(in);
    }

    @Override
    public int read() throws IOException {
      int c = super.read();
      if (c >= 0) spend(1);
      return c;
    }

    @Override
    public int read(byte[] bytes, int offset, int length) throws IOException {
      int read = super.read(bytes, offset, length);
      spend(Math.max(0, read));
      return read;
    }

    private void spend(int bytes) {
      left -= bytes;
      if (left < 0) throw new GtfsException("Archive refusée : son contenu dépasse 3 Go une fois ouvert.");
    }
  }

  private void warn(Csv csv, String message) {
    warn(file, csv.line(), message);
  }

  private void warn(String name, int line, String message) {
    warnings.merge(name + message, new Warning(name, line, message, 1), (old, x) -> new Warning(old.file, old.line, old.message, old.count + 1));
  }

  private static int number(String text, int fallback) {
    try {
      return text.isEmpty() ? fallback : Integer.parseInt(text);
    } catch (NumberFormatException e) {
      return fallback;
    }
  }

  private static double decimal(String text) {
    try {
      return Double.parseDouble(text);
    } catch (NumberFormatException e) {
      return Double.NaN;
    }
  }

  private static LocalDate date(String text) {
    try {
      return LocalDate.parse(text, DateTimeFormatter.BASIC_ISO_DATE);
    } catch (DateTimeException e) {
      return null;
    }
  }

  /** « 25:10:00 » : 1 h 10 le lendemain. Au plus dix jours. */
  static int time(String text) {
    var parts = text.split(":", -1);
    if (parts.length != 3) return MISSING;
    int h = number(parts[0].strip(), -1), m = number(parts[1], -1), s = number(parts[2], -1);
    return h < 0 || h > 240 || m < 0 || m > 59 || s < 0 || s > 59 ? MISSING : h * 3600 + m * 60 + s;
  }
}
