package fr.carreau.engine;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Feuille de calcul. Après une modification, seules les cellules qui en dépendent sont recalculées, chacune une fois,
 * dans l'ordre des dépendances. N'est pas prévue pour plusieurs fils d'exécution à la fois.
 */
public final class Sheet {
  /** Total des cellules lues par toutes les formules : borne la durée d'un recalcul complet. */
  static final long MAX_COST = 10_000_000;

  /** Ce qu'on affiche : le type sert à l'alignement. */
  public record View(String input, String text, Kind kind) {
    public static final View EMPTY = new View("", "", Kind.TEXT);
  }

  public enum Kind {
    NUMBER,
    TEXT,
    BOOL,
    ERROR
  }

  private static final class Cell {
    final String input;
    /** Nul si la cellule ne contient pas de formule valide ; value est alors définitive. */
    final Expr expr;
    final Set<Ref> points = new HashSet<>();
    final Set<Area> areas = new HashSet<>();
    final long cost;
    Value value;

    Cell(String input) {
      this.input = input;
      Expr parsed = null;
      if (isFormula(input)) {
        try {
          parsed = Parser.parse(input);
          collect(parsed);
          value = Value.BLANK;
        } catch (SyntaxException e) {
          value = e.error();
        }
      } else {
        value = literal(input);
      }
      expr = parsed;
      cost = 1 + points.size() + areas.stream().mapToLong(Area::size).sum();
    }

    /** Une longue suite d'opérations s'emboîte par la gauche : on la descend sans récursion. */
    private void spine(Expr expr) {
      while (true) {
        if (expr instanceof Expr.Binary b) { collect(b.right()); expr = b.left(); }
        else if (expr instanceof Expr.Percent p) expr = p.operand();
        else break;
      }
      collect(expr);
    }

    private void collect(Expr expr) {
      switch (expr) {
        case Expr.Constant c -> {}
        case Expr.Cell c -> points.add(c.ref());
        case Expr.Range r -> areas.add(r.area());
        case Expr.Negate n -> collect(n.operand());
        case Expr.Plus p -> collect(p.operand());
        case Expr.Percent p -> spine(p);
        case Expr.Binary b -> spine(b);
        case Expr.Call c -> c.arguments().forEach(this::collect);
      }
    }
  }

  private final Cell[][] grid = new Cell[Ref.ROWS][];
  private final Map<Ref, Set<Ref>> pointWatchers = new HashMap<>();
  private final Map<Area, Set<Ref>> areaWatchers = new HashMap<>();
  /** Plages surveillées, rangées par colonne : évite de toutes les parcourir à chaque changement. */
  private final List<Set<Area>> areasByColumn = new ArrayList<>();
  private final Evaluator evaluator = new Evaluator(this::valueAt);
  private long cost;

  public Sheet() {
    for (int c = 0; c < Ref.COLS; c++) areasByColumn.add(new HashSet<>());
  }

  public Sheet(Map<Ref, String> inputs) {
    this();
    set(inputs);
  }

  static boolean isFormula(String input) {
    return input.length() > 1 && input.charAt(0) == '=';
  }

  private static Value literal(String input) {
    // Une apostrophe initiale force le texte, par exemple pour un code « 0012 ».
    if (input.startsWith("'")) return new Value.Text(input.substring(1));
    if (input.equalsIgnoreCase("vrai")) return new Value.Bool(true);
    if (input.equalsIgnoreCase("faux")) return new Value.Bool(false);
    return Numbers.parse(input).<Value>map(Value.Num::new).orElseGet(() -> new Value.Text(input));
  }

  // Lecture

  private Cell cell(int row, int col) {
    return grid[row] == null ? null : grid[row][col];
  }

  private Cell cell(Ref ref) {
    return cell(ref.row(), ref.col());
  }

  private Value valueAt(int row, int col) {
    var cell = cell(row, col);
    return cell == null ? Value.BLANK : cell.value;
  }

  public Value value(Ref ref) {
    return valueAt(ref.row(), ref.col());
  }

  public String input(Ref ref) {
    var cell = cell(ref);
    return cell == null ? "" : cell.input;
  }

  public View view(Ref ref) {
    var cell = cell(ref);
    if (cell == null) return View.EMPTY;
    var kind = switch (cell.value) {
      case Value.Num n -> Kind.NUMBER;
      case Value.Bool b -> Kind.BOOL;
      case Value.Err e -> Kind.ERROR;
      default -> Kind.TEXT;
    };
    // Une valeur saisie s'affiche comme elle a été tapée : « 12,50 » ou « 5 % » gardent leur forme.
    boolean asTyped = !isFormula(cell.input) && kind == Kind.NUMBER;
    return new View(cell.input, asTyped ? cell.input : Evaluator.text(cell.value), kind);
  }

  /** Contenu saisi de toutes les cellules remplies, ligne par ligne. */
  public Map<Ref, String> inputs() {
    var inputs = new LinkedHashMap<Ref, String>();
    for (int r = 0; r < grid.length; r++) {
      if (grid[r] == null) continue;
      for (int c = 0; c < Ref.COLS; c++) if (grid[r][c] != null) inputs.put(new Ref(r, c), grid[r][c].input);
    }
    return inputs;
  }

  // Modification

  /** Remplace des contenus et recalcule. Renvoie les cellules dont le contenu ou la valeur a changé. */
  public Set<Ref> set(Map<Ref, String> changes) {
    var replaced = new LinkedHashMap<Ref, Cell>();
    long newCost = cost;
    for (var change : changes.entrySet()) {
      var before = cell(change.getKey());
      var input = change.getValue();
      if (input.equals(before == null ? "" : before.input)) continue;
      var after = input.isEmpty() ? null : new Cell(input);
      newCost += (after == null ? 0 : after.cost) - (before == null ? 0 : before.cost);
      replaced.put(change.getKey(), after);
    }
    if (newCost > MAX_COST) throw new TooHeavyException();
    cost = newCost;
    replaced.forEach(this::put);
    var changed = new LinkedHashSet<>(replaced.keySet());
    recalculate(replaced.keySet(), changed);
    return changed;
  }

  private void put(Ref ref, Cell cell) {
    var before = cell(ref);
    if (before != null) {
      for (var point : before.points) unwatch(pointWatchers, point, ref);
      for (var area : before.areas) {
        if (unwatch(areaWatchers, area, ref)) for (int c = area.left(); c <= area.right(); c++) areasByColumn.get(c).remove(area);
      }
    }
    if (cell != null) {
      for (var point : cell.points) pointWatchers.computeIfAbsent(point, k -> new HashSet<>()).add(ref);
      for (var area : cell.areas) {
        areaWatchers.computeIfAbsent(area, k -> new HashSet<>()).add(ref);
        for (int c = area.left(); c <= area.right(); c++) areasByColumn.get(c).add(area);
      }
      if (grid[ref.row()] == null) grid[ref.row()] = new Cell[Ref.COLS];
    }
    if (grid[ref.row()] != null) grid[ref.row()][ref.col()] = cell;
  }

  /** Renvoie true si plus personne ne surveille cette clé. */
  private static <K> boolean unwatch(Map<K, Set<Ref>> watchers, K key, Ref ref) {
    var set = watchers.get(key);
    set.remove(ref);
    return set.isEmpty() && watchers.remove(key) != null;
  }

  /** Cellules dont la formule lit directement celle-ci. */
  private Collection<Ref> dependents(Ref ref) {
    var found = new HashSet<>(pointWatchers.getOrDefault(ref, Set.of()));
    for (var area : areasByColumn.get(ref.col())) if (area.contains(ref)) found.addAll(areaWatchers.get(area));
    return found;
  }

  private static final class Visit {
    final Ref ref;
    final int index;
    final Iterator<Ref> next;
    int low;
    boolean loop;

    Visit(Ref ref, int index, Collection<Ref> dependents) {
      this.ref = ref;
      this.index = index;
      this.low = index;
      this.loop = dependents.contains(ref);
      this.next = dependents.iterator();
    }
  }

  /**
   * Algorithme de Tarjan à partir des cellules modifiées. Il découvre les cellules à recalculer, repère les cycles
   * (groupes de plusieurs cellules, ou cellule qui se lit elle-même) et livre les groupes des plus dépendants aux
   * moins dépendants : il suffit de les reprendre à l'envers. Écrit sans récursion, car une chaîne peut compter des
   * dizaines de milliers de cellules.
   */
  private void recalculate(Collection<Ref> roots, Set<Ref> changed) {
    var visits = new HashMap<Ref, Visit>();
    var grouped = new HashSet<Ref>();
    var path = new ArrayDeque<Visit>();
    var pending = new ArrayDeque<Ref>();
    var order = new ArrayList<Ref>();
    var cyclic = new HashSet<Ref>();
    for (var root : roots) {
      if (visits.containsKey(root)) continue;
      enter(root, visits, path, pending);
      while (!path.isEmpty()) {
        var visit = path.peek();
        if (visit.next.hasNext()) {
          var target = visit.next.next();
          var known = visits.get(target);
          if (known == null) enter(target, visits, path, pending);
          else if (!grouped.contains(target)) visit.low = Math.min(visit.low, known.index);
          continue;
        }
        path.pop();
        if (!path.isEmpty()) path.peek().low = Math.min(path.peek().low, visit.low);
        if (visit.low != visit.index) continue;
        boolean cycle = visit.loop || !pending.peek().equals(visit.ref);
        Ref member;
        do {
          member = pending.pop();
          grouped.add(member);
          order.add(member);
          if (cycle) cyclic.add(member);
        } while (!member.equals(visit.ref));
      }
    }
    for (int i = order.size() - 1; i >= 0; i--) {
      var ref = order.get(i);
      var cell = cell(ref);
      if (cell == null || cell.expr == null) continue;
      var value = cyclic.contains(ref) ? Value.Err.CYCLE : evaluator.result(cell.expr);
      if (!value.equals(cell.value)) changed.add(ref);
      cell.value = value;
    }
  }

  private void enter(Ref ref, Map<Ref, Visit> visits, ArrayDeque<Visit> path, ArrayDeque<Ref> pending) {
    var visit = new Visit(ref, visits.size(), dependents(ref));
    visits.put(ref, visit);
    path.push(visit);
    pending.push(ref);
  }

  /**
   * Contenu de la feuille après une insertion ou une suppression, formules adaptées. La feuille n'est pas modifiée.
   *
   * @throws IllegalStateException si une insertion ferait sortir des cellules remplies de la feuille
   */
  public Map<Ref, String> restructured(Structure structure) {
    var result = new TreeMap<Ref, String>();
    for (var entry : inputs().entrySet()) {
      var to = structure.move(entry.getKey());
      if (to != null) result.put(to, Rewriter.follow(entry.getValue(), structure));
      else if (structure.insert()) throw new IllegalStateException("La feuille est pleine");
    }
    return result;
  }

  public static List<String> functions() {
    return Function.names();
  }
}
