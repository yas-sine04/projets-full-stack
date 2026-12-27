package fr.pouls.query;

import com.google.re2j.Pattern;
import com.google.re2j.PatternSyntaxException;
import fr.pouls.query.Expr.Card;
import fr.pouls.query.Expr.Type;
import fr.pouls.store.Labels;
import fr.pouls.store.Matcher;
import fr.pouls.store.Samples;
import fr.pouls.store.Store;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Évalue une requête à tous les instants demandés d'un coup : chaque série n'est décompressée qu'une fois, et les
 * étiquettes ne sont comparées qu'une fois, quel que soit le nombre d'instants.
 */
public final class Engine {
  /** « Pas de valeur à cet instant », à ne pas confondre avec un NaN mesuré. */
  static final double NONE = Samples.STALE;
  private static final long LOOKBACK = 5 * 60_000L, TIMEOUT = 30_000;
  public static final int MAX_STEPS = 11_000;
  private static final long MAX_SAMPLES = 50_000_000;

  /** Une série du résultat : une valeur par instant, ou NONE. */
  public record Row(Labels labels, double[] values) {
    public boolean has(int step) { return !Samples.isStale(values[step]); }
  }
  /** rows si type est VECTOR, numbers si SCALAR, text si TEXT. */
  public record Result(Type type, long[] times, List<Row> rows, double[] numbers, String text) {}

  private final Store store;
  private final Semaphore places = new Semaphore(Math.max(2, Runtime.getRuntime().availableProcessors()));

  public Engine(Store store) { this.store = store; }

  public Result instant(String query, long time) { return run(Parser.parse(query), time, time, 1); }

  public Result range(String query, long start, long end, long step) {
    var e = Parser.parse(query);
    if (e.type() != Type.SCALAR && e.type() != Type.VECTOR) throw new QueryException("Une courbe se trace à partir de séries ou d'un nombre, pas de " + e.type().words + ".");
    if (step <= 0) throw new QueryException("Le pas doit être positif.");
    if (end < start) throw new QueryException("La fin précède le début.");
    if ((end - start) / step > MAX_STEPS) throw new QueryException("Plus de " + MAX_STEPS + " points par série : augmenter le pas.");
    return run(e, start, end, step);
  }

  /** Les mesures telles qu'enregistrées, pour une sélection sur une durée. */
  public List<Map.Entry<Labels, Samples>> raw(Expr.Select s, long time) {
    long end = time - s.offset();
    var budget = new Run(new long[] {time});
    var out = new ArrayList<Map.Entry<Labels, Samples>>();
    for (var f : store.find(s.matchers(), end - s.range() + 1, end)) { var data = budget.load(f, end - s.range() + 1, end, true); if (data.size > 0) out.add(Map.entry(f.labels(), data)); }
    return out;
  }

  private Result run(Expr e, long start, long end, long step) {
    var times = new long[(int) ((end - start) / step) + 1];
    for (int i = 0; i < times.length; i++) times[i] = start + i * step;
    try {
      if (!places.tryAcquire(10, TimeUnit.SECONDS)) throw new QueryException("Trop de requêtes en même temps, réessayer dans un instant.");
    } catch (InterruptedException x) {
      Thread.currentThread().interrupt();
      throw new QueryException("Requête interrompue.");
    }
    try {
      var run = new Run(times);
      return switch (e.type()) {
        case SCALAR -> new Result(Type.SCALAR, times, List.of(), run.scalar(e), null);
        case TEXT -> new Result(Type.TEXT, times, List.of(), null, ((Expr.Text) e).value());
        case VECTOR -> new Result(Type.VECTOR, times, run.vector(e).stream().filter(r -> { for (int i = 0; i < r.values.length; i++) if (r.has(i)) return true; return false; }).toList(), null, null);
        case RANGE -> throw new QueryException("Ajouter une fonction autour, comme rate(…).");
      };
    } finally {
      places.release();
    }
  }

  private final class Run {
    private final long[] times;
    private final int steps;
    private final Budget budget;

    Run(long[] times) { this(times, new Budget()); }
    private Run(long[] times, Budget budget) { this.times = times; this.steps = times.length; this.budget = budget; }

    double[] scalar(Expr e) {
      var out = new double[steps];
      switch (e) {
        case Expr.Number n -> Arrays.fill(out, n.value());
        case Expr.Negate n -> { var v = scalar(n.of()); for (int i = 0; i < steps; i++) out[i] = -v[i]; }
        case Expr.Binary b -> {
          var l = scalar(b.left());
          var r = scalar(b.right());
          for (int i = 0; i < steps; i++) out[i] = b.bool() ? (Functions.compare(b.op(), l[i], r[i]) ? 1 : 0) : Functions.apply(b.op(), l[i], r[i]);
        }
        case Expr.Call c when c.name().equals("time") -> { for (int i = 0; i < steps; i++) out[i] = times[i] / 1000.0; }
        case Expr.Call c when c.name().equals("pi") -> Arrays.fill(out, Math.PI);
        case Expr.Call c -> {
          var rows = vector(c.args().getFirst());
          for (int i = 0; i < steps; i++) {
            int found = 0;
            for (var r : rows) if (r.has(i)) { found++; out[i] = r.values[i]; }
            if (found != 1) out[i] = Double.NaN;
          }
        }
        default -> throw new IllegalArgumentException("Pas un nombre");
      }
      return out;
    }

    List<Row> vector(Expr e) {
      budget.check();
      return switch (e) {
        case Expr.Select s -> select(s, false);
        case Expr.Negate n -> map(vector(n.of()), (v, i) -> -v);
        case Expr.Aggregate a -> aggregate(a);
        case Expr.Binary b when b.left().type() == Type.SCALAR || b.right().type() == Type.SCALAR -> withNumber(b);
        case Expr.Binary b when b.op().equals("and") || b.op().equals("or") || b.op().equals("unless") -> sets(b);
        case Expr.Binary b -> pairs(b);
        case Expr.Call c -> call(c);
        default -> throw new IllegalArgumentException("Pas des séries");
      };
    }

    // Lecture

    private Samples load(Store.Found f, long from, long to, boolean dropStale) {
      var data = new Samples();
      f.read(from, to, data);
      budget.spend(data.size);
      if (!dropStale) return data;
      int n = 0;
      for (int i = 0; i < data.size; i++) if (!Samples.isStale(data.v[i])) { data.t[n] = data.t[i]; data.v[n++] = data.v[i]; }
      data.size = n;
      return data;
    }

    private List<Row> select(Expr.Select s, boolean timestamps) {
      long from = times[0] - s.offset() - LOOKBACK + 1, to = times[steps - 1] - s.offset();
      var found = store.find(s.matchers(), from, to);
      budget.spend((long) found.size() * steps / 8);
      var out = new ArrayList<Row>(found.size());
      for (var f : found) {
        var data = load(f, from, to, false);
        var values = new double[steps];
        for (int i = 0, next = 0; i < steps; i++) {
          long t = times[i] - s.offset();
          while (next < data.size && data.t[next] <= t) next++;
          boolean fresh = next > 0 && data.t[next - 1] > t - LOOKBACK && !Samples.isStale(data.v[next - 1]);
          values[i] = !fresh ? NONE : timestamps ? data.t[next - 1] / 1000.0 : data.v[next - 1];
        }
        out.add(new Row(f.labels(), values));
      }
      return out;
    }

    private record Series(Labels labels, long[] t, double[] v, int size) {}

    private List<Series> ranges(Expr e) {
      if (e instanceof Expr.Select s) {
        long from = times[0] - s.offset() - s.range() + 1, to = times[steps - 1] - s.offset();
        return store.find(s.matchers(), from, to).stream().map(f -> { var d = load(f, from, to, true); return new Series(f.labels(), d.t, d.v, d.size); }).toList();
      }
      // Une sous-requête : on évalue l'intérieur à des instants ronds, puis on traite le résultat comme des mesures.
      var q = (Expr.Subquery) e;
      long step = q.step() > 0 ? q.step() : 60_000, first = Math.floorDiv(times[0] - q.offset() - q.range(), step) * step + step, last = Math.floorDiv(times[steps - 1] - q.offset(), step) * step;
      if (last < first) return List.of();
      if ((last - first) / step > 200_000) throw new QueryException("Sous-requête trop fine : augmenter son pas.");
      var inner = new long[(int) ((last - first) / step) + 1];
      for (int i = 0; i < inner.length; i++) inner[i] = first + i * step;
      var run = new Run(inner, budget);
      var rows = q.of().type() == Type.SCALAR ? List.of(new Row(Labels.EMPTY, run.scalar(q.of()))) : run.vector(q.of());
      budget.spend((long) rows.size() * inner.length);
      var out = new ArrayList<Series>();
      for (var r : rows) {
        var t = new long[inner.length];
        var v = new double[inner.length];
        int n = 0;
        for (int i = 0; i < inner.length; i++) if (r.has(i)) { t[n] = inner[i]; v[n++] = r.values[i]; }
        out.add(new Series(r.labels, t, v, n));
      }
      return out;
    }

    private static long range(Expr e) { return e instanceof Expr.Select s ? s.range() : ((Expr.Subquery) e).range(); }
    private static long offset(Expr e) { return e instanceof Expr.Select s ? s.offset() : ((Expr.Subquery) e).offset(); }

    // Fonctions

    private List<Row> call(Expr.Call c) {
      var args = c.args();
      if (Functions.OVER_TIME.contains(c.name())) {
        boolean first = args.getFirst().type() == Type.RANGE;
        var of = args.get(first ? 0 : 1);
        var parameter = args.size() == 2 ? scalar(args.get(first ? 1 : 0)) : null;
        long range = range(of), offset = offset(of);
        var out = new ArrayList<Row>();
        for (var s : ranges(of)) {
          budget.check();
          var values = new double[steps];
          for (int i = 0, lo = 0, hi = 0; i < steps; i++) {
            long end = times[i] - offset, start = end - range;
            while (hi < s.size && s.t[hi] <= end) hi++;
            while (lo < hi && s.t[lo] <= start) lo++;
            budget.spend((hi - lo) / 8);
            values[i] = Functions.overTime(c.name(), s.t, s.v, lo, hi, start, end, parameter == null ? 0 : parameter[i]);
          }
          out.add(new Row(c.name().equals("last_over_time") ? s.labels : s.labels.withoutName(), values));
        }
        return distinct(out);
      }
      switch (c.name()) {
        case "vector" -> { return List.of(new Row(Labels.EMPTY, scalar(args.getFirst()))); }
        case "timestamp" -> {
          if (args.getFirst() instanceof Expr.Select s) return distinct(select(s, true).stream().map(r -> new Row(r.labels.withoutName(), r.values)).toList());
          return map(vector(args.getFirst()), (v, i) -> times[i] / 1000.0);
        }
        case "sort", "sort_desc" -> {
          var rows = vector(args.getFirst());
          if (steps > 1) return rows;
          var order = Comparator.<Row>comparingDouble(r -> Double.isNaN(r.values[0]) ? Double.POSITIVE_INFINITY : c.name().equals("sort") ? r.values[0] : -r.values[0]);
          return rows.stream().filter(r -> r.has(0)).sorted(order).toList();
        }
        case "absent", "absent_over_time" -> { return absent(args.getFirst()); }
        case "histogram_quantile" -> { return histogram(scalar(args.get(0)), vector(args.get(1))); }
        case "label_replace" -> {
          var p = pattern(text(args.get(4)));
          var target = text(args.get(1));
          var template = text(args.get(2)).replaceAll("\\$(\\d)", "\\${$1}");
          return distinct(vector(args.getFirst()).stream().map(r -> {
            var m = p.matcher(r.labels.get(text(args.get(3))));
            return m.matches() ? new Row(r.labels.with(target, expand(template, m)), r.values) : r;
          }).toList());
        }
        case "label_join" -> {
          return distinct(vector(args.getFirst()).stream().map(r -> new Row(r.labels.with(text(args.get(1)), String.join(text(args.get(2)), args.subList(3, args.size()).stream().map(a -> r.labels.get(text(a))).toList())), r.values)).toList());
        }
        default -> {
          var rows = args.isEmpty() ? List.of(new Row(Labels.EMPTY, Arrays.stream(times).mapToDouble(t -> t / 1000.0).toArray())) : vector(args.getFirst());
          var x = args.size() > 1 ? scalar(args.get(1)) : null;
          var y = args.size() > 2 ? scalar(args.get(2)) : null;
          // Des bornes inversées ne laissent passer personne.
          return map(rows, (v, i) -> c.name().equals("clamp") && x[i] > y[i] ? NONE : Functions.simple(c.name(), v, x == null ? 1 : x[i], y == null ? 0 : y[i]));
        }
      }
    }

    private static String text(Expr e) { return ((Expr.Text) e).value(); }
    private static Pattern pattern(String regex) {
      try { return Pattern.compile(regex, Pattern.DOTALL); } catch (PatternSyntaxException e) { throw new QueryException("Expression régulière invalide : " + e.getDescription() + "."); }
    }
    private static String expand(String template, com.google.re2j.Matcher m) {
      var out = new StringBuilder();
      for (int i = 0; i < template.length(); i++) {
        int end = template.startsWith("${", i) ? template.indexOf('}', i) : -1;
        if (end < 0) { out.append(template.charAt(i)); continue; }
        var group = template.substring(i + 2, end);
        try {
          var value = group.matches("\\d{1,3}") ? (Integer.parseInt(group) <= m.groupCount() ? m.group(Integer.parseInt(group)) : "") : m.group(group);
          if (value != null) out.append(value);
        } catch (IllegalArgumentException e) { /* groupe inconnu : vide */ }
        i = end;
      }
      return out.toString();
    }

    private interface Change { double apply(double value, int step); }

    /** Change les valeurs ; le nom de la mesure disparaît, puisque ce n'est plus elle. */
    private List<Row> map(List<Row> rows, Change change) {
      return distinct(rows.stream().map(r -> {
        var v = new double[steps];
        for (int i = 0; i < steps; i++) v[i] = r.has(i) ? change.apply(r.values[i], i) : NONE;
        return new Row(r.labels.withoutName(), v);
      }).toList());
    }

    /** Deux séries qui ont fini par porter les mêmes étiquettes n'en font qu'une, si elles ne se chevauchent pas. */
    private List<Row> distinct(List<Row> rows) {
      var seen = new LinkedHashMap<Labels, Row>();
      for (var r : rows) {
        var other = seen.get(r.labels);
        if (other == null) { seen.put(r.labels, r); continue; }
        var v = other.values.clone();
        for (int i = 0; i < steps; i++) {
          if (!r.has(i)) continue;
          if (other.has(i)) throw new QueryException("Plusieurs séries se retrouvent avec les mêmes étiquettes : " + r.labels + ".");
          v[i] = r.values[i];
        }
        seen.put(r.labels, new Row(r.labels, v));
      }
      return List.copyOf(seen.values());
    }

    private List<Row> absent(Expr of) {
      var present = new boolean[steps];
      List<Matcher> matchers = of instanceof Expr.Select s ? s.matchers() : List.of();
      if (of.type() == Type.RANGE) {
        long range = range(of), offset = offset(of);
        for (var s : ranges(of)) for (int i = 0, k = 0; i < steps; i++) { while (k < s.size && s.t[k] <= times[i] - offset - range) k++; present[i] |= k < s.size && s.t[k] <= times[i] - offset; }
      } else for (var r : vector(of)) for (int i = 0; i < steps; i++) present[i] |= r.has(i);
      var labels = new TreeMap<String, String>();
      for (var m : matchers) {
        if (m.label().equals(Labels.NAME)) continue;
        if (m.op() == Matcher.Op.EQUAL && matchers.stream().filter(o -> o.label().equals(m.label())).count() == 1) labels.put(m.label(), m.value());
      }
      var v = new double[steps];
      for (int i = 0; i < steps; i++) v[i] = present[i] ? NONE : 1;
      return List.of(new Row(Labels.of(labels), v));
    }

    private List<Row> histogram(double[] q, List<Row> rows) {
      record Bucket(double limit, Row row) {}
      var groups = new LinkedHashMap<Labels, List<Bucket>>();
      for (var r : rows) {
        double limit;
        try { limit = number(r.labels.get("le")); } catch (NumberFormatException e) { continue; }
        groups.computeIfAbsent(r.labels.without(List.of("le", Labels.NAME)), l -> new ArrayList<>()).add(new Bucket(limit, r));
      }
      var out = new ArrayList<Row>();
      groups.forEach((labels, buckets) -> {
        buckets.sort(Comparator.comparingDouble(Bucket::limit));
        var v = new double[steps];
        for (int i = 0; i < steps; i++) {
          var limits = new double[buckets.size()];
          var counts = new double[buckets.size()];
          int n = 0;
          for (var b : buckets) if (b.row.has(i)) { limits[n] = b.limit; counts[n++] = b.row.values[i]; }
          v[i] = n == 0 ? NONE : Functions.histogramQuantile(q[i], limits, counts, n);
        }
        out.add(new Row(labels, v));
      });
      return out;
    }

    // Regroupements

    private List<Row> aggregate(Expr.Aggregate a) {
      var rows = vector(a.of());
      var parameter = a.parameter() == null ? null : scalar(a.parameter());
      var groups = new LinkedHashMap<Labels, List<Row>>();
      for (var r : rows) groups.computeIfAbsent(a.without() ? r.labels.without(a.labels()).withoutName() : r.labels.only(a.labels()), l -> new ArrayList<>()).add(r);
      if (a.op().equals("topk") || a.op().equals("bottomk")) return top(groups, parameter, a.op().equals("topk"));
      var out = new ArrayList<Row>();
      groups.forEach((labels, members) -> {
        budget.check();
        var v = new double[steps];
        var at = new double[members.size()];
        for (int i = 0; i < steps; i++) {
          int n = 0;
          for (var r : members) if (r.has(i)) at[n++] = r.values[i];
          v[i] = n == 0 ? NONE : summary(a.op(), at, n, parameter == null ? 0 : parameter[i]);
        }
        out.add(new Row(labels, v));
      });
      return out;
    }

    private static double summary(String op, double[] v, int n, double parameter) {
      return switch (op) {
        case "sum" -> Functions.sum(v, 0, n);
        case "avg" -> Functions.sum(v, 0, n) / n;
        case "min" -> { double m = v[0]; for (int i = 1; i < n; i++) if (v[i] < m || Double.isNaN(m)) m = v[i]; yield m; }
        case "max" -> { double m = v[0]; for (int i = 1; i < n; i++) if (v[i] > m || Double.isNaN(m)) m = v[i]; yield m; }
        case "count" -> n;
        case "group" -> 1;
        case "stdvar" -> Functions.variance(v, 0, n);
        case "stddev" -> Math.sqrt(Functions.variance(v, 0, n));
        case "quantile" -> Functions.quantile(parameter, Arrays.copyOf(v, n));
        default -> throw new IllegalArgumentException(op);
      };
    }

    private List<Row> top(Map<Labels, List<Row>> groups, double[] k, boolean largest) {
      var out = new ArrayList<Row>();
      for (var members : groups.values()) {
        var kept = new LinkedHashMap<Row, double[]>();
        for (int i = 0; i < steps; i++) {
          budget.check();
          int step = i;
          if (Double.isNaN(k[i])) throw new QueryException("Le nombre de séries à garder n'est pas un nombre.");
          var sorted = members.stream().filter(r -> r.has(step))
              .sorted(Comparator.comparing((Row r) -> Double.isNaN(r.values[step])).thenComparingDouble(r -> largest ? -r.values[step] : r.values[step])).limit(Math.max(0, (long) k[i])).toList();
          for (var r : sorted) kept.computeIfAbsent(r, x -> { var v = new double[steps]; Arrays.fill(v, NONE); return v; })[i] = r.values[i];
        }
        kept.forEach((r, v) -> out.add(new Row(r.labels, v)));
      }
      return out;
    }

    // Opérations entre deux côtés

    private List<Row> withNumber(Expr.Binary b) {
      boolean numberLeft = b.left().type() == Type.SCALAR;
      var numbers = scalar(numberLeft ? b.left() : b.right());
      var rows = vector(numberLeft ? b.right() : b.left());
      boolean comparison = comparison(b.op());
      if (!comparison || b.bool()) return map(rows, (v, i) -> { double l = numberLeft ? numbers[i] : v, r = numberLeft ? v : numbers[i]; return comparison ? (Functions.compare(b.op(), l, r) ? 1 : 0) : Functions.apply(b.op(), l, r); });
      return rows.stream().map(row -> {
        var out = new double[steps];
        for (int i = 0; i < steps; i++) out[i] = row.has(i) && Functions.compare(b.op(), numberLeft ? numbers[i] : row.values[i], numberLeft ? row.values[i] : numbers[i]) ? row.values[i] : NONE;
        return new Row(row.labels, out);
      }).toList();
    }

    private static boolean comparison(String op) { return switch (op) { case "==", "!=", ">", "<", ">=", "<=" -> true; default -> false; }; }

    private static Labels signature(Labels l, Expr.Matching m) { return m.on() ? l.only(m.labels()) : l.without(m.labels()).withoutName(); }

    private List<Row> sets(Expr.Binary b) {
      var left = vector(b.left());
      var right = vector(b.right());
      boolean or = b.op().equals("or"), and = b.op().equals("and");
      var present = new HashMap<Labels, boolean[]>();
      for (var r : or ? left : right) { var p = present.computeIfAbsent(signature(r.labels, b.matching()), l -> new boolean[steps]); for (int i = 0; i < steps; i++) p[i] |= r.has(i); }
      var out = new ArrayList<Row>(or ? left : List.of());
      for (var r : or ? right : left) {
        var p = present.get(signature(r.labels, b.matching()));
        var v = new double[steps];
        for (int i = 0; i < steps; i++) v[i] = r.has(i) && (p != null && p[i]) == and ? r.values[i] : NONE;
        out.add(new Row(r.labels, v));
      }
      return or ? distinct(out) : out;
    }

    private List<Row> pairs(Expr.Binary b) {
      var m = b.matching();
      boolean swapped = m.card() == Card.ONE_TO_MANY, comparison = comparison(b.op());
      var many = vector(swapped ? b.right() : b.left());
      var one = new HashMap<Labels, List<Row>>();
      for (var r : vector(swapped ? b.left() : b.right())) one.computeIfAbsent(signature(r.labels, m), l -> new ArrayList<>()).add(r);
      var out = new LinkedHashMap<Labels, double[]>();
      var taken = new HashMap<Labels, boolean[]>();
      for (var r : many) {
        budget.check();
        var key = signature(r.labels, m);
        for (var o : one.getOrDefault(key, List.of())) {
          var labels = !comparison || b.bool() ? r.labels.withoutName() : r.labels;
          if (m.card() == Card.ONE_TO_ONE) labels = m.on() ? labels.only(m.labels()) : labels.without(m.labels());
          for (var l : m.include()) labels = labels.with(l, o.labels.get(l));
          double[] v = null;
          boolean[] used = null;
          for (int i = 0; i < steps; i++) {
            if (!r.has(i) || !o.has(i)) continue;
            for (var other : one.get(key)) if (other != o && other.has(i)) throw new QueryException("Plusieurs séries d'un même côté correspondent à " + key + " : préciser avec on, ignoring ou un regroupement.");
            if (used == null) used = taken.computeIfAbsent(m.card() == Card.ONE_TO_ONE ? key : labels, l -> new boolean[steps]);
            double x = swapped ? o.values[i] : r.values[i], y = swapped ? r.values[i] : o.values[i], value;
            if (!comparison) value = Functions.apply(b.op(), x, y);
            else if (b.bool()) value = Functions.compare(b.op(), x, y) ? 1 : 0;
            else if (Functions.compare(b.op(), x, y)) value = x;
            else { if (m.card() == Card.ONE_TO_ONE) mark(used, i, key); continue; }
            mark(used, i, key);
            if (v == null) { v = out.computeIfAbsent(labels, l -> { var n = new double[steps]; Arrays.fill(n, NONE); return n; }); }
            v[i] = value;
          }
        }
      }
      var rows = new ArrayList<Row>();
      out.forEach((labels, v) -> rows.add(new Row(labels, v)));
      return rows;
    }

    private static void mark(boolean[] used, int step, Labels key) {
      if (used[step]) throw new QueryException("Plusieurs séries correspondent à une seule de l'autre côté (" + key + ") : utiliser group_left ou group_right.");
      used[step] = true;
    }
  }

  static double number(String text) {
    return switch (text) { case "+Inf", "Inf" -> Double.POSITIVE_INFINITY; case "-Inf" -> Double.NEGATIVE_INFINITY; default -> Double.parseDouble(text); };
  }

  private static final class Budget {
    private final long deadline = System.nanoTime() + TIMEOUT * 1_000_000;
    private long samples;
    void spend(long n) {
      samples += n;
      if (samples > MAX_SAMPLES) throw new QueryException("Cette requête lit trop de mesures : réduire la durée ou préciser les étiquettes.");
      check();
    }
    void check() { if (System.nanoTime() > deadline) throw new QueryException("Requête abandonnée après " + TIMEOUT / 1000 + " secondes."); }
  }
}
