package fr.quai.gtfs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import fr.quai.Demo;
import fr.quai.plan.Changes;
import fr.quai.plan.Day;
import fr.quai.plan.Planner;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GtfsReaderTest {
  @TempDir
  Path folder;

  private static Map<String, String> small() {
    var files = new HashMap<String, String>();
    files.put("agency.txt", "agency_name,agency_timezone\nRéseau,Europe/Paris\n");
    files.put("stops.txt", """
        \uFEFFstop_id,stop_name,stop_lat,stop_lon,location_type,parent_station,wheelchair_boarding\r
        G,"Gare, parvis ""nord""\",48.0,2.0,1,,1\r
        G1,Quai 1,48.0,2.0,0,G,\r
        G2,Quai 2,48.0,2.0001,0,G,2\r
        B1,"Gare, parvis ""nord""\",48.0005,2.0,,,\r
        M,Mairie,48.05,2.0,,,1\r
        P,Port,48.1,2.0,,,1\r
        X,Nulle part,0,0,,,\r
        """);
    files.put("routes.txt", "route_id,route_short_name,route_type,route_color,route_text_color\nR,1,3,ffff00,FFFFFF\nS,2,109,zzz,\n");
    files.put("trips.txt", "route_id,service_id,trip_id,trip_headsign\nR,SEM,T,Port\nS,SEM,U,Port\nR,SEM,SEUL,Port\nR,SEM,RECUL,Port\nZ,SEM,V,Port\n");
    // Rangs dans le désordre, heure du milieu absente, heures avant 10 h sans zéro.
    files.put("stop_times.txt", """
        trip_id,arrival_time,departure_time,stop_id,stop_sequence,pickup_type
        T, 9:20:00,9:20:00,P,30,1
        T,9:00:00,9:00:00,G1,5,
        T,,,M,12,
        U,00:00:00,00:00:00,G1,1,
        U,00:10:00,00:10:00,P,2,
        SEUL,09:00:00,09:00:00,G1,1,
        RECUL,09:00:00,09:00:00,G1,1,
        RECUL,08:00:00,08:00:00,P,2,
        T,9:10:00,9:10:00,INCONNU,13,
        """);
    files.put("frequencies.txt", "trip_id,start_time,end_time,headway_secs\nU,06:00:00,07:00:00,1200\n");
    files.put("calendar.txt", "service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date\nSEM,1,1,1,1,1,0,0,20260302,20260313\n");
    files.put("calendar_dates.txt", "service_id,date,exception_type\nSEM,20260304,2\nSEM,20260315,1\n");
    return files;
  }

  private Path zip(Map<String, String> files) throws IOException {
    var path = Files.createTempFile(folder, "x", ".zip");
    try (var zip = new ZipOutputStream(Files.newOutputStream(path))) {
      for (var f : files.entrySet()) {
        zip.putNextEntry(new ZipEntry(f.getKey()));
        zip.write(f.getValue().getBytes(StandardCharsets.UTF_8));
      }
    }
    return path;
  }

  @Test
  void readsARealisticFileAndReportsItsDefects() throws IOException {
    var result = GtfsReader.read(zip(small()));
    var t = result.timetable();
    // Le poteau de bus porte le nom de la gare et la touche : un seul arrêt pour les gens.
    assertThat(t.stations).extracting(s -> s.name()).containsExactly("Gare, parvis \"nord\"", "Mairie", "Port");
    assertThat(t.stations[0].stops()).hasSize(3);
    assertThat(t.stops).extracting(s -> s.accessible()).containsExactly(true, false, false, true, true);
    // Blanc sur jaune est illisible : le texte passe en noir. 109 est un train de banlieue.
    assertThat(t.lines[0].ink()).isEqualTo("000000");
    assertThat(t.lines[1].mode()).isEqualTo("TRAIN");
    assertThat(t.trips).extracting(x -> x.id()).containsExactlyInAnyOrder("T", "U@21600", "U@22800", "U@24000");
    var trip = t.trips[t.trip("T")];
    assertThat(trip.depart()).containsExactly(9 * 3600, 9 * 3600 + 600, 9 * 3600 + 1200);
    assertThat(trip.flags()).containsExactly(3, 3, 2);
    assertThat(t.starts).isEqualTo(LocalDate.of(2026, 3, 2));
    assertThat(t.ends).isEqualTo(LocalDate.of(2026, 3, 15));
    assertThat(t.runs(0, LocalDate.of(2026, 3, 3))).isTrue();
    for (int d : new int[] {4, 7, 14, 16}) assertThat(t.runs(0, LocalDate.of(2026, 3, d))).isFalse();
    assertThat(t.runs(0, LocalDate.of(2026, 3, 15))).isTrue();
    assertThat(result.warnings()).extracting(w -> w.file() + " " + w.line() + " " + w.count()).containsExactlyInAnyOrder("stops.txt 8 1", "trips.txt 6 1", "stop_times.txt 10 1", "stop_times.txt 0 1", "stop_times.txt 0 1");
  }

  @Test
  void explainsWhyAFileCannotBeUsed() throws IOException {
    var files = small();
    files.remove("stops.txt");
    assertThatThrownBy(() -> GtfsReader.read(zip(files))).hasMessageContaining("Il manque stops.txt");
    var other = small();
    other.put("trips.txt", "route_id,trip_id\nR,T\n");
    assertThatThrownBy(() -> GtfsReader.read(zip(other))).hasMessageContaining("trips.txt : il manque la colonne « service_id »");
    var zone = small();
    zone.put("agency.txt", "agency_name,agency_timezone\nX,Mars/Olympus\n");
    assertThatThrownBy(() -> GtfsReader.read(zip(zone))).hasMessageContaining("fuseau horaire inconnu");
    var text = Files.writeString(folder.resolve("a.zip"), "pas une archive");
    assertThatThrownBy(() -> GtfsReader.read(text)).isInstanceOf(GtfsException.class).hasMessageContaining("n'est pas une archive zip");
  }

  /** Un fichier abîmé est lu ou refusé avec une explication, mais ne provoque jamais de panne. */
  @Test
  void survivesDamage() throws IOException {
    var random = new Random(3);
    var names = List.copyOf(small().keySet());
    int read = 0;
    for (int i = 0; i < 3_000; i++) {
      var files = small();
      for (int n = 1 + random.nextInt(4); n > 0; n--) {
        files.computeIfPresent(names.get(random.nextInt(names.size())), (k, text) -> {
          if (text.isEmpty()) return text;
          int at = random.nextInt(text.length());
          return switch (random.nextInt(4)) {
            case 0 -> text.substring(0, at);
            case 1 -> text.substring(0, at) + (char) (32 + random.nextInt(95)) + text.substring(at + 1);
            case 2 -> text.substring(0, at) + new String[] {"\"", ",", "\n", "-", "999999999999", "0"}[random.nextInt(6)] + text.substring(at);
            default -> text.replaceFirst("\\d+", "" + random.nextInt());
          };
        });
      }
      var path = zip(files);
      try {
        var t = GtfsReader.read(path).timetable();
        new Day(t, t.starts, false, Changes.NONE);
        read++;
      } catch (GtfsException e) {
        assertThat(e.getMessage()).isNotBlank();
      }
      Files.delete(path);
    }
    assertThat(read).isBetween(500, 2_900);
    byte[] whole = Files.readAllBytes(zip(small()));
    for (int i = 0; i < 1_000; i++) {
      byte[] bad = whole.clone();
      for (int n = 0; n < 3; n++) bad[random.nextInt(bad.length)] = (byte) random.nextInt();
      var path = Files.write(folder.resolve("b.zip"), Arrays.copyOf(bad, bad.length - random.nextInt(30)));
      try {
        GtfsReader.read(path);
      } catch (GtfsException e) {
        assertThat(e.getMessage()).isNotBlank();
      }
    }
  }

  @Test
  void readsCsvLikeASpreadsheet() throws IOException {
    var csv = new Csv(new ByteArrayInputStream("a,b\n\n\"x\ny\",\"\"\"\"\n1\n,\n3,4".getBytes(StandardCharsets.UTF_8)));
    assertThat(csv.next()).isTrue();
    assertThat(csv.get(0) + "|" + csv.get(1)).isEqualTo("x\ny|\"");
    assertThat(csv.next()).isTrue();
    assertThat(csv.get(0) + "|" + csv.get(1)).isEqualTo("1|");
    assertThat(csv.next()).isTrue();
    assertThat(csv.get(1)).isEmpty();
    assertThat(csv.next()).isTrue();
    assertThat(csv.line()).isEqualTo(7);
    assertThat(csv.get(1)).isEqualTo("4");
    assertThat(csv.next()).isFalse();
  }

  @Test
  void plansInTheDemoCity() throws IOException {
    var path = folder.resolve("demo.zip");
    Demo.write(path, LocalDate.of(2026, 3, 1), LocalDate.of(2026, 4, 30));
    var result = GtfsReader.read(path);
    assertThat(result.warnings()).isEmpty();
    var t = result.timetable();
    var day = new Day(t, LocalDate.of(2026, 3, 3), false, Changes.NONE);
    var plage = place(t, "Plage");
    var plateau = place(t, "Plateau");
    var journeys = Planner.plan(day, plage, plateau, 8 * 3600, false).journeys();
    assertThat(journeys).isNotEmpty().allSatisfy(j -> {
      assertThat(j.depart()).isGreaterThanOrEqualTo(8 * 3600);
      assertThat(j.arrive() - j.depart()).isLessThan(3600);
    });
    assertThat(Planner.plan(day, plage, plateau, 9 * 3600, true).journeys()).isNotEmpty().allSatisfy(j -> assertThat(j.arrive()).isLessThanOrEqualTo(9 * 3600));
    // Arsenal n'a pas d'ascenseur : inaccessible en fauteuil, traversé sans s'y arrêter.
    var wheels = new Day(t, LocalDate.of(2026, 3, 3), true, Changes.NONE);
    assertThat(Planner.plan(wheels, place(t, "Université"), place(t, "Grand Large"), 8 * 3600, false).journeys()).isNotEmpty();
    assertThat(Planner.plan(wheels, place(t, "Université"), place(t, "Arsenal"), 8 * 3600, false).journeys()).isEmpty();
    // 1 h du matin, nuit de jeudi à vendredi : la ligne N, notée 25:00 la veille.
    var friday = new Day(t, LocalDate.of(2026, 3, 6), false, Changes.NONE);
    var night = Planner.plan(friday, place(t, "Aéroport"), place(t, "Docks"), 3600, false).journeys();
    assertThat(night.getFirst().rides().getFirst().run().date).isEqualTo(LocalDate.of(2026, 3, 5));
    assertThat(night.getFirst().arrive()).isLessThan(3 * 3600);
  }

  private static Planner.Place place(fr.quai.plan.Timetable t, String name) {
    int i = t.station(name);
    return new Planner.Place(i, t.stations[i].lat(), t.stations[i].lon());
  }
}
