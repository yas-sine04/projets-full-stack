package fr.quai.plan;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.TreeSet;

/**
 * Recherche d'itinéraires par tours (algorithme RAPTOR, Delling, Pajor et Werneck, 2012) : le tour k trouve où l'on
 * peut arriver, et quand, en empruntant k véhicules. Les heures de départ sont essayées de la plus tardive à la plus
 * proche en gardant les résultats : on obtient tous les compromis entre partir tard, arriver tôt et changer peu.
 */
public final class Raptor {
  static final int NEVER = 1_000_000_000;

  /** Quai joignable à pied depuis le départ, ou depuis lequel on rejoint l'arrivée. */
  public record Access(int stop, int seconds) {}

  /** Trajet dans un véhicule, entre deux passages d'une course. */
  public record Ride(Day.Run run, int board, int alight) {}

  public record Found(int depart, int arrive, List<Ride> rides) {}

  private record Node(Node previous, Day.Pattern pattern, int run, int board, int alight) {}

  private final Day.Net net;
  private final int rounds;
  /** Par nombre de véhicules empruntés : première arrivée connue, et première heure où l'on peut remonter. */
  private final int[][] best;
  private final int[][] ready;
  private final Node[][] node;
  private BitSet next = new BitSet();

  private Raptor(Day.Net net, int rounds) {
    this.net = net;
    this.rounds = rounds;
    int stops = net.at().length;
    best = new int[rounds + 1][stops];
    ready = new int[rounds + 1][stops];
    node = new Node[rounds + 1][stops];
    for (int[] row : best) Arrays.fill(row, NEVER);
    for (int[] row : ready) Arrays.fill(row, NEVER);
  }

  /** Itinéraires dont le départ est entre from et from + window. */
  public static List<Found> departing(Day day, List<Access> origins, List<Access> targets, int from, int window, int rides) {
    return new Raptor(day.forward, rides).search(origins, targets, from, window);
  }

  /** Itinéraires dont l'arrivée est entre until - window et until. */
  public static List<Found> arriving(Day day, List<Access> origins, List<Access> targets, int until, int window, int rides) {
    return new Raptor(day.mirror(), rides).search(targets, origins, -until, window).stream().map(f -> {
      var turned = f.rides.reversed().stream().map(r -> new Ride(r.run, r.run.size() - 1 - r.alight, r.run.size() - 1 - r.board)).toList();
      return new Found(-f.arrive, -f.depart, turned);
    }).toList();
  }

  private List<Found> search(List<Access> origins, List<Access> targets, int from, int window) {
    int stops = net.at().length;
    int[] egress = new int[stops];
    int[] access = new int[stops];
    Arrays.fill(egress, NEVER);
    Arrays.fill(access, NEVER);
    for (var t : targets) egress[t.stop] = Math.min(egress[t.stop], t.seconds);
    for (var o : origins) access[o.stop] = Math.min(access[o.stop], o.seconds);

    int[] target = new int[rounds + 1];
    Arrays.fill(target, NEVER);
    var reached = new Node[rounds + 1];
    int[] first = new int[net.patterns().length];
    Arrays.fill(first, NEVER);
    var found = new ArrayList<Found>();

    for (int start : starts(access, from, window).descendingSet()) {
      int[] before = target.clone();
      next.clear();
      for (var o : origins) relax(0, o.stop, start + o.seconds, null);
      for (int k = 1; k <= rounds && !next.isEmpty(); k++) {
        var marked = next;
        next = new BitSet(stops);
        var queue = new ArrayList<Integer>();
        for (int s = marked.nextSetBit(0); s >= 0; s = marked.nextSetBit(s + 1)) {
          int[] at = net.at()[s];
          for (int a = 0; a < at.length; a += 2) {
            if (first[at[a]] == NEVER) queue.add(at[a]);
            first[at[a]] = Math.min(first[at[a]], at[a + 1]);
          }
        }
        for (int p : queue) {
          ride(k, net.patterns()[p], first[p], egress, target, reached);
          first[p] = NEVER;
        }
      }
      for (int k = 1; k <= rounds; k++) if (target[k] < before[k] && target[k] < target[k - 1]) found.add(found(reached[k], target[k], access));
    }
    return found;
  }

  /** Heures auxquelles il est utile de partir : celles qui permettent d'attraper tout juste un véhicule. */
  private TreeSet<Integer> starts(int[] access, int from, int window) {
    var starts = new TreeSet<Integer>();
    for (int s = 0; s < access.length; s++) {
      if (access[s] == NEVER) continue;
      int[] at = net.at()[s];
      for (int a = 0; a < at.length; a += 2) {
        var p = net.patterns()[at[a]];
        int call = at[a + 1];
        if ((p.flags()[call] & Timetable.BOARD) == 0) continue;
        for (int r = earliest(p, call, from + access[s], p.runs().length); r < p.runs().length; r++) {
          int start = p.depart()[r * p.size() + call] - access[s];
          if (start > from + window) break;
          starts.add(start);
        }
      }
    }
    return starts;
  }

  /** Parcourt une ligne : descend partout où c'est utile, monte dans le premier véhicule attrapable. */
  private void ride(int k, Day.Pattern p, int from, int[] egress, int[] target, Node[] reached) {
    int size = p.size();
    int run = -1;
    int board = 0;
    Node previous = null;
    for (int i = from; i < size; i++) {
      int stop = p.stops()[i];
      if (run >= 0 && (p.flags()[i] & Timetable.ALIGHT) != 0) {
        int time = p.arrive()[run * size + i];
        if (time < best[k][stop] && time < target[k]) {
          var here = new Node(previous, p, run, board, i);
          for (int m = k; m <= rounds && time < best[m][stop]; m++) best[m][stop] = time;
          int arrival = after(time, egress[stop]);
          for (int m = k; m <= rounds && arrival < target[m]; m++) {
            target[m] = arrival;
            reached[m] = here;
          }
          relax(k, stop, after(time, net.walks().change[stop]), here);
          int[] to = net.walks().to[stop];
          for (int w = 0; w < to.length; w++) relax(k, to[w], time + net.walks().seconds[stop][w], here);
        }
      }
      int time = ready[k - 1][stop];
      if (time < NEVER && (p.flags()[i] & Timetable.BOARD) != 0 && (run < 0 || run > 0 && time <= p.depart()[(run - 1) * size + i])) {
        int r = earliest(p, i, time, run < 0 ? p.runs().length : run);
        if (r < p.runs().length) {
          run = r;
          board = i;
          previous = node[k - 1][stop];
        }
      }
    }
  }

  /** Une heure valable avec k véhicules l'est aussi avec davantage : les tours suivants en profitent. */
  private void relax(int k, int stop, int time, Node from) {
    if (time >= ready[k][stop]) return;
    for (int m = k; m <= rounds && time < ready[m][stop]; m++) {
      ready[m][stop] = time;
      node[m][stop] = from;
    }
    next.set(stop);
  }

  /** « Jamais » reste « jamais », même ajouté à une heure négative (la recherche à l'envers en est pleine). */
  private static int after(int time, int seconds) {
    return seconds == NEVER ? NEVER : time + seconds;
  }

  /** Première course, avant la n° end, qui part du passage donné à cette heure ou plus tard. */
  static int earliest(Day.Pattern p, int call, int time, int end) {
    int low = 0;
    int high = end;
    while (low < high) {
      int middle = (low + high) >>> 1;
      if (p.depart()[middle * p.size() + call] < time) low = middle + 1;
      else high = middle;
    }
    return low;
  }

  private static Found found(Node last, int arrive, int[] access) {
    var rides = new ArrayList<Ride>();
    for (var n = last; n != null; n = n.previous) rides.add(new Ride(n.pattern.runs()[n.run], n.board, n.alight));
    var ordered = List.copyOf(rides.reversed());
    var node = last;
    while (node.previous != null) node = node.previous;
    int depart = node.pattern.depart()[node.run * node.pattern.size() + node.board] - access[node.pattern.stops()[node.board]];
    return new Found(depart, arrive, ordered);
  }
}
