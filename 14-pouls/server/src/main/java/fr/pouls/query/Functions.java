package fr.pouls.query;

import static fr.pouls.query.Expr.Type.RANGE;
import static fr.pouls.query.Expr.Type.SCALAR;
import static fr.pouls.query.Expr.Type.TEXT;
import static fr.pouls.query.Expr.Type.VECTOR;

import fr.pouls.query.Expr.Type;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Les calculs, sans séries ni étiquettes. */
final class Functions {
  record Signature(int least, int most, List<Type> types) {}

  /** Celles qui résument une durée en un nombre. */
  static final Set<String> OVER_TIME = Set.of("rate", "irate", "increase", "delta", "idelta", "deriv", "predict_linear", "changes", "resets", "avg_over_time", "min_over_time", "max_over_time", "sum_over_time",
      "count_over_time", "last_over_time", "present_over_time", "stddev_over_time", "stdvar_over_time", "quantile_over_time");
  static final Map<String, Signature> SIGNATURES = signatures();

  private static Map<String, Signature> signatures() {
    var m = new HashMap<String, Signature>();
    for (var f : OVER_TIME) m.put(f, new Signature(1, 1, List.of(RANGE)));
    m.put("predict_linear", new Signature(2, 2, List.of(RANGE, SCALAR)));
    m.put("quantile_over_time", new Signature(2, 2, List.of(SCALAR, RANGE)));
    m.put("absent_over_time", new Signature(1, 1, List.of(RANGE)));
    for (var f : List.of("abs", "ceil", "floor", "sqrt", "exp", "ln", "log2", "log10", "sgn", "scalar", "timestamp", "sort", "sort_desc", "absent")) m.put(f, new Signature(1, 1, List.of(VECTOR)));
    for (var f : List.of("minute", "hour", "day_of_week", "day_of_month", "day_of_year", "days_in_month", "month", "year")) m.put(f, new Signature(0, 1, List.of(VECTOR)));
    m.put("round", new Signature(1, 2, List.of(VECTOR, SCALAR)));
    m.put("clamp", new Signature(3, 3, List.of(VECTOR, SCALAR, SCALAR)));
    m.put("clamp_min", new Signature(2, 2, List.of(VECTOR, SCALAR)));
    m.put("clamp_max", new Signature(2, 2, List.of(VECTOR, SCALAR)));
    m.put("vector", new Signature(1, 1, List.of(SCALAR)));
    m.put("time", new Signature(0, 0, List.of()));
    m.put("pi", new Signature(0, 0, List.of()));
    m.put("histogram_quantile", new Signature(2, 2, List.of(SCALAR, VECTOR)));
    m.put("label_replace", new Signature(5, 5, List.of(VECTOR, TEXT, TEXT, TEXT, TEXT)));
    m.put("label_join", new Signature(3, Integer.MAX_VALUE, List.of(VECTOR, TEXT, TEXT, TEXT)));
    return Map.copyOf(m);
  }

  static double apply(String op, double a, double b) {
    return switch (op) {
      case "+" -> a + b;
      case "-" -> a - b;
      case "*" -> a * b;
      case "/" -> a / b;
      case "%" -> a % b;
      case "^" -> a == 1 ? 1 : Math.pow(a, b);
      case "atan2" -> Math.atan2(a, b);
      default -> throw new IllegalArgumentException(op);
    };
  }
  static boolean compare(String op, double a, double b) {
    return switch (op) { case "==" -> a == b; case "!=" -> a != b; case ">" -> a > b; case "<" -> a < b; case ">=" -> a >= b; case "<=" -> a <= b; default -> throw new IllegalArgumentException(op); };
  }

  /** Applique une fonction à un seul nombre. */
  static double simple(String name, double v, double x, double y) {
    return switch (name) {
      case "abs" -> Math.abs(v);
      case "ceil" -> Math.ceil(v);
      case "floor" -> Math.floor(v);
      case "sqrt" -> Math.sqrt(v);
      case "exp" -> Math.exp(v);
      case "ln" -> Math.log(v);
      case "log2" -> Math.log(v) / Math.log(2);
      case "log10" -> Math.log10(v);
      case "sgn" -> v > 0 ? 1 : v < 0 ? -1 : v;
      case "round" -> { double inverse = 1 / x; yield Math.floor(v * inverse + 0.5) / inverse; }
      case "clamp" -> Math.max(x, Math.min(y, v));
      case "clamp_min" -> Math.max(x, v);
      case "clamp_max" -> Math.min(x, v);
      default -> date(name, v);
    };
  }
  private static double date(String name, double seconds) {
    if (!Double.isFinite(seconds)) return Double.NaN;
    ZonedDateTime d = Instant.ofEpochSecond((long) seconds).atZone(ZoneOffset.UTC);
    return switch (name) {
      case "minute" -> d.getMinute();
      case "hour" -> d.getHour();
      case "day_of_week" -> d.getDayOfWeek().getValue() % 7;
      case "day_of_month" -> d.getDayOfMonth();
      case "day_of_year" -> d.getDayOfYear();
      case "days_in_month" -> d.toLocalDate().lengthOfMonth();
      case "month" -> d.getMonthValue();
      case "year" -> d.getYear();
      default -> throw new IllegalArgumentException(name);
    };
  }

  /** Rend NaN « absent » (Engine.NONE) quand il n'y a pas assez de mesures. Les mesures sont celles de lo à hi exclu, dans ]start, end]. */
  static double overTime(String name, long[] t, double[] v, int lo, int hi, long start, long end, double parameter) {
    int n = hi - lo;
    if (n == 0) return Engine.NONE;
    switch (name) {
      case "rate", "increase", "delta" -> { return extrapolated(name, t, v, lo, hi, start, end); }
      case "irate", "idelta" -> {
        if (n < 2) return Engine.NONE;
        double a = v[hi - 2], b = v[hi - 1];
        if (name.equals("idelta")) return b - a;
        return (b < a ? b : b - a) / ((t[hi - 1] - t[hi - 2]) / 1000.0);
      }
      case "deriv", "predict_linear" -> {
        if (n < 2) return Engine.NONE;
        long origin = name.equals("deriv") ? t[lo] : end;
        double sx = 0, sy = 0, sxy = 0, sxx = 0;
        boolean constant = true;
        for (int i = lo; i < hi; i++) { double x = (t[i] - origin) / 1000.0; sx += x; sy += v[i]; sxy += x * v[i]; sxx += x * x; constant &= v[i] == v[lo]; }
        double slope = constant ? (Double.isInfinite(v[lo]) ? Double.NaN : 0) : (sxy - sx * sy / n) / (sxx - sx * sx / n);
        double base = constant && slope == 0 ? v[lo] : sy / n - slope * sx / n;
        return name.equals("deriv") ? slope : slope * parameter + base;
      }
      case "changes" -> { int c = 0; for (int i = lo + 1; i < hi; i++) if (v[i] != v[i - 1] && !(Double.isNaN(v[i]) && Double.isNaN(v[i - 1]))) c++; return c; }
      case "resets" -> { int c = 0; for (int i = lo + 1; i < hi; i++) if (v[i] < v[i - 1]) c++; return c; }
      case "count_over_time" -> { return n; }
      case "last_over_time" -> { return v[hi - 1]; }
      case "present_over_time" -> { return 1; }
      case "min_over_time" -> { double m = v[lo]; for (int i = lo; i < hi; i++) if (v[i] < m || Double.isNaN(m)) m = v[i]; return m; }
      case "max_over_time" -> { double m = v[lo]; for (int i = lo; i < hi; i++) if (v[i] > m || Double.isNaN(m)) m = v[i]; return m; }
      case "sum_over_time" -> { return sum(v, lo, hi); }
      case "avg_over_time" -> { return sum(v, lo, hi) / n; }
      case "stdvar_over_time" -> { return variance(v, lo, hi); }
      case "stddev_over_time" -> { return Math.sqrt(variance(v, lo, hi)); }
      case "quantile_over_time" -> { return quantile(parameter, Arrays.copyOfRange(v, lo, hi)); }
      default -> throw new IllegalArgumentException(name);
    }
  }

  /** Somme de Kahan-Neumaier : additionner mille fois 0,1 doit donner 100. */
  static double sum(double[] v, int lo, int hi) {
    double sum = 0, lost = 0;
    for (int i = lo; i < hi; i++) {
      double next = sum + v[i];
      if (Double.isInfinite(next)) lost = 0; else lost += Math.abs(sum) >= Math.abs(v[i]) ? sum - next + v[i] : v[i] - next + sum;
      sum = next;
    }
    return sum + lost;
  }
  static double variance(double[] v, int lo, int hi) {
    double mean = 0, m2 = 0;
    for (int i = lo; i < hi; i++) { double d = v[i] - mean; mean += d / (i - lo + 1); m2 += d * (v[i] - mean); }
    return m2 / (hi - lo);
  }
  static double quantile(double q, double[] values) {
    if (values.length == 0 || Double.isNaN(q)) return Double.NaN;
    if (q < 0) return Double.NEGATIVE_INFINITY;
    if (q > 1) return Double.POSITIVE_INFINITY;
    var boxed = values.clone();
    Arrays.sort(boxed); // place les NaN à la fin ; Prometheus les compte comme les plus petits
    int nan = 0;
    while (nan < boxed.length && Double.isNaN(boxed[boxed.length - 1 - nan])) nan++;
    if (nan > 0) { var s = new double[boxed.length]; Arrays.fill(s, 0, nan, Double.NaN); System.arraycopy(boxed, 0, s, nan, boxed.length - nan); boxed = s; }
    double rank = q * (boxed.length - 1);
    int low = (int) Math.max(0, Math.floor(rank)), high = Math.min(boxed.length - 1, low + 1);
    double weight = rank - Math.floor(rank);
    return boxed[low] * (1 - weight) + boxed[high] * weight;
  }

  /**
   * Les mesures ne tombent pas pile aux bords de la durée demandée : on prolonge la pente jusqu'aux bords, sauf s'ils sont
   * trop loin pour que la série y existait sans doute, et jamais en dessous de zéro pour un compteur.
   */
  private static double extrapolated(String name, long[] t, double[] v, int lo, int hi, long start, long end) {
    int n = hi - lo;
    if (n < 2) return Engine.NONE;
    boolean counter = !name.equals("delta");
    double result = v[hi - 1] - v[lo];
    if (counter) for (int i = lo + 1; i < hi; i++) if (v[i] < v[i - 1]) result += v[i - 1];
    double before = (t[lo] - start) / 1000.0, after = (end - t[hi - 1]) / 1000.0, covered = (t[hi - 1] - t[lo]) / 1000.0, step = covered / (n - 1);
    if (before >= step * 1.1) before = step / 2;
    if (counter && result > 0 && v[lo] >= 0) before = Math.min(before, covered * (v[lo] / result));
    if (after >= step * 1.1) after = step / 2;
    double factor = (covered + before + after) / covered;
    if (name.equals("rate")) factor /= (end - start) / 1000.0;
    return result * factor;
  }

  /** limits croissantes et counts cumulés ; interpole dans la tranche qui contient le rang voulu. */
  static double histogramQuantile(double q, double[] limits, double[] counts, int size) {
    if (Double.isNaN(q)) return Double.NaN;
    if (q < 0) return Double.NEGATIVE_INFINITY;
    if (q > 1) return Double.POSITIVE_INFINITY;
    int n = 0;
    for (int i = 0; i < size; i++) {
      if (n > 0 && limits[n - 1] == limits[i]) counts[n - 1] += counts[i];
      else { limits[n] = limits[i]; counts[n++] = counts[i]; }
    }
    // Les tranches sont lues l'une après l'autre : une plus grande peut sembler contenir moins qu'une plus petite.
    for (int i = 1; i < n; i++) if (counts[i] < counts[i - 1]) counts[i] = counts[i - 1];
    if (n < 2 || limits[n - 1] != Double.POSITIVE_INFINITY) return Double.NaN;
    double total = counts[n - 1];
    if (total == 0 || Double.isNaN(total)) return Double.NaN;
    double rank = q * total;
    int b = 0;
    while (b < n - 1 && counts[b] < rank) b++;
    if (b == n - 1) return limits[n - 2];
    if (b == 0 && limits[0] <= 0) return limits[0];
    double from = b == 0 ? 0 : limits[b - 1], inside = counts[b], ahead = rank;
    if (b > 0) { inside -= counts[b - 1]; ahead -= counts[b - 1]; }
    return from + (limits[b] - from) * (ahead / inside);
  }
}
