package fr.quai.gtfs;

import java.util.ArrayDeque;
import java.util.BitSet;
import java.util.List;

/** Allège un tracé : retire les points à moins de dix mètres de la ligne (Douglas et Peucker). */
final class Shapes {
  private static final double TOLERANCE = 10 / 111_000d;

  private Shapes() {}

  /** points : rang, latitude, longitude. Rend latitudes et longitudes à la suite. */
  static double[] simplify(List<double[]> points) {
    var kept = new BitSet();
    kept.set(0);
    kept.set(points.size() - 1);
    var work = new ArrayDeque<int[]>();
    work.push(new int[] {0, points.size() - 1});
    while (!work.isEmpty()) {
      var part = work.pop();
      double far = TOLERANCE;
      int at = -1;
      for (int i = part[0] + 1; i < part[1]; i++) {
        double d = distance(points.get(i), points.get(part[0]), points.get(part[1]));
        if (d > far) {
          far = d;
          at = i;
        }
      }
      if (at < 0) continue;
      kept.set(at);
      work.push(new int[] {part[0], at});
      work.push(new int[] {at, part[1]});
    }
    return kept.stream().boxed().flatMapToDouble(i -> java.util.stream.DoubleStream.of(points.get(i)[1], points.get(i)[2])).toArray();
  }

  private static double distance(double[] p, double[] a, double[] b) {
    double scale = Math.cos(Math.toRadians(a[1]));
    double x = (b[2] - a[2]) * scale, y = b[1] - a[1], px = (p[2] - a[2]) * scale, py = p[1] - a[1];
    double length = x * x + y * y;
    double t = length == 0 ? 0 : Math.clamp((px * x + py * y) / length, 0, 1);
    return Math.hypot(px - t * x, py - t * y);
  }
}
