package fr.folio.bank;

import java.text.Normalizer;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** Retrouve quelles écritures correspondent à quelles lignes de relevé, ou quel règlement solde quelles factures. */
public final class Matcher {
  /** amount : positif pour une entrée d'argent (ou un débit), négatif pour une sortie. */
  public record Item(long id, LocalDate day, long amount, String text) {}

  /** sure : il n'y a pas d'autre possibilité, d'un côté comme de l'autre. */
  public record Proposal(long bank, List<Long> lines, boolean sure) {}

  /** Un chèque peut mettre des semaines à être encaissé ; une écriture peut aussi être saisie un peu après. */
  private static final int DAYS_AFTER = 45;
  private static final int DAYS_BEFORE = 10;
  private static final int LARGEST_GROUP = 8;
  private static final int BUDGET = 200_000;

  private record Pair(Item bank, Item line, double cost) {}

  private Matcher() {}

  public static List<Proposal> propose(List<Item> bank, List<Item> ledger) {
    var byAmount = ledger.stream().collect(Collectors.groupingBy(Item::amount));
    var pairs = new ArrayList<Pair>();
    var bankChoices = new HashMap<Long, Integer>();
    var lineChoices = new HashMap<Long, Integer>();
    for (var b : bank) {
      for (var l : byAmount.getOrDefault(b.amount, List.of())) {
        if (!near(b, l)) continue;
        pairs.add(new Pair(b, l, Math.abs(ChronoUnit.DAYS.between(l.day, b.day)) + 15 * (1 - likeness(b.text, l.text))));
        bankChoices.merge(b.id, 1, Integer::sum);
        lineChoices.merge(l.id, 1, Integer::sum);
      }
    }
    pairs.sort(Comparator.comparingDouble(Pair::cost).thenComparing(p -> p.bank.id).thenComparing(p -> p.line.id));
    var found = new ArrayList<Proposal>();
    var usedBank = new HashSet<Long>();
    var usedLines = new HashSet<Long>();
    for (var p : pairs) {
      if (usedBank.contains(p.bank.id) || usedLines.contains(p.line.id)) continue;
      usedBank.add(p.bank.id);
      usedLines.add(p.line.id);
      found.add(new Proposal(p.bank.id, List.of(p.line.id), bankChoices.get(p.bank.id) == 1 && lineChoices.get(p.line.id) == 1));
    }
    // Remise de plusieurs chèques, virement groupé : une seule ligne de relevé pour plusieurs écritures.
    for (var b : bank) {
      if (usedBank.contains(b.id)) continue;
      var group = onlyGroup(ledger.stream().filter(l -> !usedLines.contains(l.id) && near(b, l)).toList(), b.amount);
      if (group.isEmpty()) continue;
      usedLines.addAll(group);
      found.add(new Proposal(b.id, group, false));
    }
    return found;
  }

  private static boolean near(Item bank, Item line) {
    long days = ChronoUnit.DAYS.between(line.day, bank.day);
    return days <= DAYS_AFTER && days >= -DAYS_BEFORE;
  }

  /** Groupes de lignes d'un même compte dont la somme est nulle. Ne propose que ce qui est sans ambiguïté. */
  public static List<List<Long>> letter(List<Item> lines) {
    var groups = new ArrayList<List<Long>>();
    var left = new ArrayList<>(lines);
    // D'abord la même référence de pièce, puis le même montant, puis un règlement pour plusieurs factures.
    var byPiece = lines.stream().filter(l -> !l.text.isBlank()).collect(Collectors.groupingBy(l -> l.text.strip().toLowerCase(java.util.Locale.ROOT), java.util.LinkedHashMap::new, Collectors.toList()));
    for (var same : byPiece.values()) take(same, groups, left);
    var bySize = left.stream().collect(Collectors.groupingBy(l -> Math.abs(l.amount), java.util.LinkedHashMap::new, Collectors.toList()));
    for (var same : bySize.values()) if (same.size() == 2) take(same, groups, left);
    for (var payment : List.copyOf(left)) {
      if (!left.contains(payment)) continue;
      var group = onlyGroup(left.stream().filter(l -> l.amount < 0 != payment.amount < 0).toList(), -payment.amount);
      if (group.isEmpty()) continue;
      var all = new ArrayList<>(group);
      all.add(payment.id);
      groups.add(all);
      left.removeIf(l -> all.contains(l.id));
    }
    return groups;
  }

  private static void take(List<Item> same, List<List<Long>> groups, List<Item> left) {
    if (same.size() < 2 || same.stream().mapToLong(Item::amount).sum() != 0) return;
    groups.add(same.stream().map(Item::id).toList());
    left.removeAll(same);
  }

  /** Les 2 à 8 éléments dont la somme fait target, si un seul groupe convient. Vide sinon, ou si c'est trop long à savoir. */
  static List<Long> onlyGroup(List<Item> items, long target) {
    int sign = Long.signum(target);
    var usable = items.stream().filter(i -> Long.signum(i.amount) == sign && Math.abs(i.amount) < Math.abs(target)).sorted(Comparator.comparingLong((Item i) -> -Math.abs(i.amount)).thenComparing(Item::id)).toList();
    var search = new GroupSearch(usable.stream().mapToLong(i -> Math.abs(i.amount)).toArray());
    search.run(0, Math.abs(target), 0);
    if (search.count != 1 || search.steps > BUDGET) return List.of();
    return Arrays.stream(search.found).mapToObj(i -> usable.get(i).id).toList();
  }

  private static final class GroupSearch {
    final long[] sizes;
    /** Somme de tout ce qui reste à partir de chaque position : inutile de continuer si elle ne suffit pas. */
    final long[] rest;
    final int[] chosen = new int[LARGEST_GROUP];
    int[] found;
    int count;
    int steps;

    GroupSearch(long[] sizes) {
      this.sizes = sizes;
      rest = new long[sizes.length + 1];
      for (int i = sizes.length - 1; i >= 0; i--) rest[i] = rest[i + 1] + sizes[i];
    }

    void run(int from, long target, int depth) {
      if (target == 0) {
        count++;
        found = Arrays.copyOf(chosen, depth);
        return;
      }
      if (depth == LARGEST_GROUP) return;
      for (int i = from; i < sizes.length && rest[i] >= target; i++) {
        if (++steps > BUDGET || count > 1) return;
        if (sizes[i] > target) continue;
        chosen[depth] = i;
        run(i + 1, target - sizes[i], depth + 1);
      }
    }
  }

  /** De 0 (rien en commun) à 1 (mêmes mots). Les nombres, dates et références ne comptent pas. */
  public static double likeness(String a, String b) {
    var left = words(a);
    var right = words(b);
    if (left.isEmpty() || right.isEmpty()) return 0;
    long common = left.stream().filter(right::contains).count();
    return (double) common / (left.size() + right.size() - common);
  }

  private static Set<String> words(String text) {
    var plain = Normalizer.normalize(text, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(java.util.Locale.ROOT);
    return Arrays.stream(plain.split("[^\\p{L}\\p{N}]+")).filter(w -> w.length() > 2 && w.chars().noneMatch(Character::isDigit)).collect(Collectors.toSet());
  }

  /** Dans past (texte → réponse), la réponse du texte le plus proche. Null si aucun ne ressemble assez. */
  public static String closest(String text, Map<String, String> past) {
    String best = null;
    double score = 0.49;
    for (var e : past.entrySet()) {
      double s = likeness(text, e.getKey());
      if (s > score) {
        score = s;
        best = e.getValue();
      }
    }
    return best;
  }
}
