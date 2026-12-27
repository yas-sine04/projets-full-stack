package fr.guichet.sla;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import fr.guichet.sla.BusinessCalendar.Hours;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import org.junit.jupiter.api.Test;

class BusinessCalendarTest {
  private static final ZoneId PARIS = ZoneId.of("Europe/Paris");
  private static final Hours OFFICE = new Hours(9 * 60, 18 * 60);

  private static BusinessCalendar office(LocalDate... holidays) {
    var week = new EnumMap<DayOfWeek, Hours>(DayOfWeek.class);
    for (int d = 1; d <= 5; d++) week.put(DayOfWeek.of(d), OFFICE);
    return new BusinessCalendar(PARIS, week, Set.of(holidays));
  }

  private static BusinessCalendar always() {
    var week = new EnumMap<DayOfWeek, Hours>(DayOfWeek.class);
    for (var d : DayOfWeek.values()) week.put(d, new Hours(0, 1440));
    return new BusinessCalendar(PARIS, week, Set.of());
  }

  private static Instant paris(String local) {
    return LocalDateTime.parse(local).atZone(PARIS).toInstant();
  }

  @Test
  void reporteAuLendemainEtSauteLeWeekEnd() {
    // Vendredi 16 h + 4 h ouvrées : 2 h vendredi, 2 h lundi.
    assertThat(office().plus(paris("2026-03-06T16:00"), Duration.ofHours(4))).isEqualTo(paris("2026-03-09T11:00"));
    assertThat(office().plus(paris("2026-03-07T12:00"), Duration.ofMinutes(1))).isEqualTo(paris("2026-03-09T09:01"));
    assertThat(office().plus(paris("2026-03-06T07:00"), Duration.ofHours(9))).isEqualTo(paris("2026-03-06T18:00"));
  }

  @Test
  void sauteLesJoursFeries() {
    assertThat(office(LocalDate.of(2026, 5, 1)).plus(paris("2026-04-30T17:00"), Duration.ofHours(2))).isEqualTo(paris("2026-05-04T10:00"));
  }

  @Test
  void compteLeTempsReelAuxChangementsDHeure() {
    var spring = paris("2026-03-29T00:00");
    var autumn = paris("2026-10-25T00:00");
    assertThat(always().between(spring, paris("2026-03-30T00:00"))).isEqualTo(Duration.ofHours(23));
    assertThat(always().between(autumn, paris("2026-10-26T00:00"))).isEqualTo(Duration.ofHours(25));
    assertThat(always().plus(spring, Duration.ofHours(23))).isEqualTo(paris("2026-03-30T00:00"));
    // Ouvert seulement pendant l'heure qui n'existe pas ce dimanche-là : on passe au suivant.
    var ghost = new BusinessCalendar(PARIS, Map.of(DayOfWeek.SUNDAY, new Hours(120, 180)), Set.of());
    assertThat(ghost.plus(spring, Duration.ofMinutes(30))).isEqualTo(paris("2026-04-05T02:30"));
  }

  @Test
  void refuseUnCalendrierSansOuverture() {
    assertThatThrownBy(() -> new BusinessCalendar(PARIS, Map.of(), Set.of())).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new Hours(600, 600)).isInstanceOf(IllegalArgumentException.class);
  }

  /** Compare au décompte minute par minute, lent mais évident, sur des calendriers et fuseaux tirés au hasard. */
  @Test
  void equivautAuDecompteMinuteParMinute() {
    var zones = new String[] {"Europe/Paris", "America/New_York", "Asia/Kolkata", "Australia/Lord_Howe", "UTC"};
    for (int seed = 0; seed < 300; seed++) {
      var random = new SplittableRandom(seed);
      var week = new EnumMap<DayOfWeek, Hours>(DayOfWeek.class);
      for (var d : DayOfWeek.values()) {
        // Aucune borne entre 1 h et 4 h : ces heures peuvent se répéter ou manquer, et « minute par minute » n'y a plus de sens.
        int opens = random.nextInt(3) == 0 ? random.nextInt(60) : 240 + random.nextInt(1200);
        int closes = Math.max(240, opens + 1) + random.nextInt(1440 - Math.max(240, opens + 1) + 1);
        if (random.nextInt(4) > 0) week.put(d, new Hours(opens, closes));
      }
      if (week.isEmpty()) continue;
      // Autour des changements d'heure de mars, avril, octobre et novembre, plus une période quelconque.
      var around = new LocalDate[] {LocalDate.of(2026, 3, 6), LocalDate.of(2026, 3, 27), LocalDate.of(2026, 4, 3), LocalDate.of(2026, 10, 23), LocalDate.of(2026, 7, 1)}[random.nextInt(5)];
      var holidays = new HashSet<LocalDate>();
      if (random.nextBoolean()) holidays.add(around.plusDays(random.nextInt(5)));
      var zone = ZoneId.of(zones[random.nextInt(zones.length)]);
      var calendar = new BusinessCalendar(zone, week, holidays);
      var from = around.atStartOfDay(zone).toInstant().plusSeconds(60L * random.nextInt(2 * 1440));

      int wanted = 1 + random.nextInt(1500);
      var clock = from;
      for (int counted = 0; counted < wanted; clock = clock.plusSeconds(60)) {
        var local = clock.atZone(zone);
        var hours = week.get(local.getDayOfWeek());
        int minute = local.getHour() * 60 + local.getMinute();
        if (hours != null && !holidays.contains(local.toLocalDate()) && minute >= hours.opens() && minute < hours.closes()) counted++;
      }
      assertThat(calendar.plus(from, Duration.ofMinutes(wanted))).as("graine %d, %s", seed, zone).isEqualTo(clock);
      assertThat(calendar.between(from, clock)).as("graine %d, %s", seed, zone).isEqualTo(Duration.ofMinutes(wanted));
    }
  }
}
