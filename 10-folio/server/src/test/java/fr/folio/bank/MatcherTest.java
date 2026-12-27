package fr.folio.bank;

import static org.assertj.core.api.Assertions.assertThat;

import fr.folio.bank.Matcher.Item;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

class MatcherTest {
  private static final LocalDate DAY = LocalDate.of(2026, 3, 10);

  private static Item item(long id, int day, long amount, String text) {
    return new Item(id, DAY.plusDays(day), amount, text);
  }

  /** Compare avec l'essai de tous les sous-ensembles. */
  @Test
  void trouveLeGroupeSeulementSIlEstUnique() {
    var random = new Random(7);
    int unique = 0;
    for (int run = 0; run < 3_000; run++) {
      int size = random.nextInt(11);
      var items = new ArrayList<Item>();
      for (int i = 0; i < size; i++) items.add(item(i, 0, (random.nextInt(6) == 0 ? -1 : 1) * (1 + random.nextInt(40)), ""));
      long target = 1 + random.nextInt(120);
      List<Long> only = List.of();
      int count = 0;
      for (int mask = 0; mask < 1 << size; mask++) {
        int bits = Integer.bitCount(mask);
        if (bits < 2 || bits > 8) continue;
        long sum = 0;
        var ids = new ArrayList<Long>();
        boolean positive = true;
        for (int i = 0; i < size; i++) {
          if ((mask >> i & 1) == 0) continue;
          sum += items.get(i).amount();
          positive &= items.get(i).amount() > 0;
          ids.add((long) i);
        }
        if (positive && sum == target) {
          count++;
          only = ids;
        }
      }
      var found = Matcher.onlyGroup(items, target);
      if (count == 1) {
        unique++;
        assertThat(found).containsExactlyInAnyOrderElementsOf(only);
      } else {
        assertThat(found).isEmpty();
      }
    }
    assertThat(unique).isGreaterThan(300);
  }

  @Test
  void renonceViteQuandCEstTropLong() {
    var items = new ArrayList<Item>();
    for (int i = 0; i < 1_000; i++) items.add(item(i, 0, 2 * (1_000 + i), ""));
    long start = System.nanoTime();
    assertThat(Matcher.onlyGroup(items, 9_001)).isEmpty();
    assertThat(System.nanoTime() - start).isLessThan(1_000_000_000L);
  }

  @Test
  void proposeSansSeTromperSurLesDoublons() {
    var bank = List.of(item(1, 5, -4500, "PRLV EDF 0319"), item(2, 6, -4500, "CB LIBRAIRIE"), item(3, 2, 12_000, "VIR DUPONT"), item(4, 3, 30_000, "REMISE CHEQUES"), item(5, 1, 99, "INCONNU"));
    var ledger = List.of(item(10, 0, -4500, "Librairie du centre"), item(11, 0, -4500, "EDF mars"), item(12, 0, 12_000, "Dupont"), item(13, 0, 10_000, "a"), item(14, 0, 20_000, "b"), item(15, -60, 99, "trop vieux"));
    var found = Matcher.propose(bank, ledger);
    assertThat(found).containsExactlyInAnyOrder(new Matcher.Proposal(3, List.of(12L), true), new Matcher.Proposal(1, List.of(11L), false), new Matcher.Proposal(2, List.of(10L), false), new Matcher.Proposal(4, List.of(14L, 13L), false));
  }

  @Test
  void lettreParPiecePuisParMontant() {
    var groups = Matcher.letter(List.of(item(1, 0, 100, "FA-1"), item(2, 9, -60, "fa-1"), item(3, 12, -40, "FA-1"), item(4, 0, 70, "FA-2"), item(5, 5, -70, ""), item(6, 0, 30, "FA-3"), item(7, 0, 25, "FA-4"), item(8, 8, -55, "")));
    assertThat(groups).hasSize(3);
    assertThat(groups.get(0)).containsExactly(1L, 2L, 3L);
    assertThat(groups.get(1)).containsExactly(4L, 5L);
    assertThat(groups.get(2)).containsExactlyInAnyOrder(6L, 7L, 8L);
  }

  @Test
  void reconnaitUneOperationHabituelle() {
    var past = Map.of("PRLV SEPA EDF CLIENTS PROF 8842", "6061", "CB BOULANGERIE PAUL 12/03", "625");
    assertThat(Matcher.closest("PRLV SEPA EDF CLIENTS PROF 9917", past)).isEqualTo("6061");
    assertThat(Matcher.closest("PRLV SEPA ORANGE", past)).isNull();
  }
}
