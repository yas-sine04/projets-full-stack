package fr.quai.plan;

import java.time.LocalDate;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Écarts entre l'horaire théorique et la réalité. */
public record Changes(Set<TripDay> cancelled, Map<TripDay, Delay> delays, List<Closure> closures) {
  public static final Changes NONE = new Changes(Set.of(), Map.of(), List.of());

  public record TripDay(int trip, LocalDate date) {}

  /** Retard pris au départ du passage n° from, et gardé ensuite. */
  public record Delay(int from, int seconds) {}

  /** Quais non desservis entre deux instants (secondes Unix, fin exclue). */
  public record Closure(BitSet stops, long from, long until) {}
}
