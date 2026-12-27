package fr.guichet.sla;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import java.util.Set;

/**
 * Temps ouvré d'une organisation : ne compte que les heures d'ouverture, hors jours fériés, à l'heure locale.
 *
 * <p>Les durées sont mesurées entre instants réels : un jour de changement d'heure compte le temps effectivement
 * ouvert, 23 ou 25 heures pour un service continu. Si une borne tombe dans l'heure répétée à l'automne, c'est sa
 * première occurrence qui compte ; dans l'heure supprimée au printemps, elle est décalée d'autant.
 */
public record BusinessCalendar(ZoneId zone, Map<DayOfWeek, Hours> week, Set<LocalDate> holidays) {
  /** Minutes depuis minuit ; closes peut valoir 1440, soit minuit le lendemain. */
  public record Hours(int opens, int closes) {
    public Hours {
      if (opens < 0 || closes > 1440 || opens >= closes) throw new IllegalArgumentException("Horaires invalides");
    }
  }

  private record Span(Instant start, Instant end) {}

  private static final int MAX_DAYS = 3_700;

  public BusinessCalendar {
    if (week.isEmpty()) throw new IllegalArgumentException("Au moins un jour ouvert est nécessaire");
    week = Map.copyOf(week);
    holidays = Set.copyOf(holidays);
  }

  /** Instant où la durée ouvrée sera écoulée. Une durée nulle ou négative renvoie from. */
  public Instant plus(Instant from, Duration work) {
    if (!work.isPositive()) return from;
    var left = work;
    var day = LocalDate.ofInstant(from, zone);
    for (int i = 0; i < MAX_DAYS; i++, day = day.plusDays(1)) {
      var span = open(day);
      if (span == null || !span.end().isAfter(from)) continue;
      var start = span.start().isAfter(from) ? span.start() : from;
      var available = Duration.between(start, span.end());
      if (left.compareTo(available) <= 0) return start.plus(left);
      left = left.minus(available);
    }
    throw new IllegalStateException("Aucune ouverture suffisante dans les dix ans");
  }

  /** Durée ouvrée entre deux instants ; nulle si to précède from. */
  public Duration between(Instant from, Instant to) {
    var total = Duration.ZERO;
    var last = LocalDate.ofInstant(to, zone);
    for (var day = LocalDate.ofInstant(from, zone); !day.isAfter(last); day = day.plusDays(1)) {
      var span = open(day);
      if (span == null) continue;
      var start = span.start().isAfter(from) ? span.start() : from;
      var end = span.end().isBefore(to) ? span.end() : to;
      if (end.isAfter(start)) total = total.plus(Duration.between(start, end));
    }
    return total;
  }

  private Span open(LocalDate day) {
    var hours = week.get(day.getDayOfWeek());
    if (hours == null || holidays.contains(day)) return null;
    var span = new Span(at(day, hours.opens()), at(day, hours.closes()));
    // Une ouverture entièrement comprise dans l'heure supprimée au printemps n'existe pas.
    return span.end().isAfter(span.start()) ? span : null;
  }

  private Instant at(LocalDate day, int minutes) {
    if (minutes == 1440) return day.plusDays(1).atStartOfDay(zone).toInstant();
    return day.atTime(minutes / 60, minutes % 60).atZone(zone).toInstant();
  }
}
