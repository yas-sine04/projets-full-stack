package fr.quai.plan;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Durées à pied entre quais proches, en secondes. */
public final class Walks {
  private static final double EARTH = 6_371_000;
  /** Une rue n'est pas une ligne droite : le trajet réel est compté 30 % plus long. */
  private static final double DETOUR = 1.3;
  private static final double SPEED = 1.15;
  private static final int CHANGE = 60;

  /** to[i] : quais joignables depuis i ; seconds[i] : durées correspondantes. */
  final int[][] to;
  final int[][] seconds;
  /** Temps pour changer de véhicule sur le même quai. */
  final int[] change;

  private Walks(int[][] to, int[][] seconds, int[] change) {
    this.to = to;
    this.seconds = seconds;
    this.change = change;
  }

  /** Correspondance imposée par l'exploitant. seconds négatif : impossible. */
  public record Rule(int from, int to, int seconds) {}

  public static Walks build(double[] lat, double[] lon, int meters, List<Rule> rules) {
    int n = lat.length;
    var links = new ArrayList<Map<Integer, Integer>>(n);
    for (int i = 0; i < n; i++) links.add(new HashMap<>());
    // Grille dont les cases font au moins la distance cherchée : seules les voisines comptent.
    double high = meters / 111_000d;
    var grid = new HashMap<Long, List<Integer>>();
    for (int i = 0; i < n; i++) grid.computeIfAbsent(cell(lat[i], lon[i], high, 0, 0), k -> new ArrayList<>()).add(i);
    for (int i = 0; i < n; i++) {
      for (int dy = -1; dy <= 1; dy++) {
        for (int dx = -1; dx <= 1; dx++) {
          for (int j : grid.getOrDefault(cell(lat[i], lon[i], high, dy, dx), List.of())) {
            double distance = distance(lat[i], lon[i], lat[j], lon[j]);
            if (i != j && distance <= meters) links.get(i).put(j, 30 + duration(distance));
          }
        }
      }
    }
    int[] change = new int[n];
    java.util.Arrays.fill(change, CHANGE);
    for (var r : rules) {
      if (r.from() == r.to()) change[r.from()] = r.seconds() < 0 ? Raptor.NEVER : r.seconds();
      else if (r.seconds() < 0) links.get(r.from()).remove(r.to());
      else links.get(r.from()).put(r.to(), r.seconds());
    }
    return of(links, change);
  }

  private static Walks of(List<Map<Integer, Integer>> links, int[] change) {
    int n = links.size();
    int[][] to = new int[n][];
    int[][] seconds = new int[n][];
    for (int i = 0; i < n; i++) {
      var link = links.get(i);
      to[i] = link.keySet().stream().mapToInt(Integer::intValue).sorted().toArray();
      seconds[i] = java.util.Arrays.stream(to[i]).map(link::get).toArray();
    }
    return new Walks(to, seconds, change);
  }

  /** Les mêmes trajets, parcourus à l'envers. */
  Walks reversed() {
    var links = new ArrayList<Map<Integer, Integer>>(to.length);
    for (int i = 0; i < to.length; i++) links.add(new HashMap<>());
    for (int i = 0; i < to.length; i++) for (int j = 0; j < to[i].length; j++) links.get(to[i][j]).put(i, seconds[i][j]);
    return of(links, change);
  }

  /** Durée entre deux quais, ou -1. */
  public int between(int from, int target) {
    int found = java.util.Arrays.binarySearch(to[from], target);
    return found < 0 ? -1 : seconds[from][found];
  }

  private static long cell(double lat, double lon, double high, int dy, int dx) {
    // La largeur d'un degré dépend de la latitude, prise au bord de la rangée pour que deux voisins s'accordent.
    long row = (long) Math.floor(lat / high) + dy;
    double edge = Math.max(Math.abs(row), Math.abs(row + 1)) * high + high;
    double wide = high / Math.max(0.01, Math.cos(Math.toRadians(Math.min(89, edge))));
    return row * 100_000_003L + (long) Math.floor(lon / wide) + dx;
  }

  public static double distance(double lat1, double lon1, double lat2, double lon2) {
    double y = Math.toRadians(lat2 - lat1);
    double x = Math.toRadians(lon2 - lon1);
    double a = Math.pow(Math.sin(y / 2), 2) + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * Math.pow(Math.sin(x / 2), 2);
    return 2 * EARTH * Math.asin(Math.min(1, Math.sqrt(a)));
  }

  public static int duration(double meters) {
    return (int) Math.round(meters * DETOUR / SPEED);
  }
}
