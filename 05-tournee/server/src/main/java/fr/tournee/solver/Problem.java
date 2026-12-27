package fr.tournee.solver;

import java.util.List;

/** Données d'une journée de livraison. Les heures sont en minutes depuis minuit. */
public record Problem(Point depot, double speedKmh, List<Vehicle> vehicles, List<Stop> stops) {
  public record Point(double lat, double lon) {}

  /** Le véhicule part du dépôt après start et y revient avant end. */
  public record Vehicle(int capacity, int start, int end) {}

  /** La livraison doit commencer entre open et close ; arrivé plus tôt, le véhicule attend. */
  public record Stop(Point at, int demand, int service, int open, int close) {}

  /** Les routes sont plus longues que le vol d'oiseau : rapport moyen constaté en Europe. */
  private static final double DETOUR = 1.3;

  private static final double EARTH_RADIUS_METERS = 6_371_000;

  public Problem {
    vehicles = List.copyOf(vehicles);
    stops = List.copyOf(stops);
  }

  /** Point numéro i : 0 est le dépôt, puis les livraisons dans l'ordre. */
  Point point(int i) {
    return i == 0 ? depot : stops.get(i - 1).at();
  }

  /** Distance estimée par la route, en mètres. */
  int meters(int from, int to) {
    var a = point(from);
    var b = point(to);
    double dLat = Math.toRadians(b.lat() - a.lat());
    double dLon = Math.toRadians(b.lon() - a.lon());
    double h = Math.pow(Math.sin(dLat / 2), 2)
        + Math.cos(Math.toRadians(a.lat())) * Math.cos(Math.toRadians(b.lat())) * Math.pow(Math.sin(dLon / 2), 2);
    return (int) Math.round(2 * EARTH_RADIUS_METERS * Math.asin(Math.min(1, Math.sqrt(h))) * DETOUR);
  }

  /** Durée de trajet en secondes, arrondie au-dessus pour ne jamais promettre trop tôt. */
  int travelSeconds(int meters) {
    return (int) Math.ceil(meters * 3.6 / speedKmh);
  }
}
