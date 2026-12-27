package fr.folio.books;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

class BooksTest {
  private static final LocalDate DAY = LocalDate.of(2026, 3, 1);

  /** Quelles que soient les écritures, pourvu qu'elles soient équilibrées. */
  @Test
  void lActifEgaleToujoursLePassif() {
    var random = new Random(4);
    var numbers = new ArrayList<>(Chart.ACCOUNTS.keySet());
    numbers.addAll(List.of("151", "181", "4096", "4191", "5186", "519", "689", "699", "713", "791"));
    for (int run = 0; run < 500; run++) {
      var balances = new TreeMap<String, long[]>();
      for (int i = random.nextInt(60); i >= 0; i--) {
        long amount = 1 + random.nextInt(1_000_000);
        balances.computeIfAbsent(numbers.get(random.nextInt(numbers.size())), k -> new long[2])[0] += amount;
        balances.computeIfAbsent(numbers.get(random.nextInt(numbers.size())), k -> new long[2])[1] += amount;
      }
      var totals = balances.entrySet().stream().map(e -> new Statements.Total(0, e.getKey(), "", e.getValue()[0], e.getValue()[1])).toList();
      var report = Statements.report(totals);
      assertThat(report.liabilities().stream().mapToLong(Statements.Section::total).sum()).isEqualTo(report.balanceTotal());
      assertThat(report.incomeTotal() - report.expenseTotal()).isEqualTo(report.result());
      // Aucun compte oublié ni compté deux fois.
      var shown = new ArrayList<String>();
      for (var sections : List.of(report.assets(), report.liabilities(), report.income(), report.expenses())) for (var s : sections) for (var i : s.items()) if (!i.number().isEmpty()) shown.add(i.number());
      assertThat(shown).containsExactlyInAnyOrderElementsOf(totals.stream().filter(t -> t.balance() != 0).map(Statements.Total::number).toList());
    }
  }

  private static Chain.Entry entry(int number, String label, long amount) {
    return new Chain.Entry(number, "OD", DAY, "P1", label, Instant.ofEpochSecond(1_000), null, false, List.of(new Chain.Line("512", "", amount, 0), new Chain.Line("706", "", 0, amount)));
  }

  @Test
  void toutChangementModifieLesEmpreintesSuivantes() {
    var first = Chain.next(Chain.start(), entry(1, "Vente", 1000));
    var second = Chain.next(first, entry(2, "Vente", 1000));
    assertThat(Chain.next(Chain.next(Chain.start(), entry(1, "Vente", 1001)), entry(2, "Vente", 1000))).isNotEqualTo(second);
    // Déplacer une lettre d'un champ à l'autre ne passe pas inaperçu.
    assertThat(Chain.next(first, new Chain.Entry(2, "OD", DAY, "P1V", "ente", Instant.ofEpochSecond(1_000), null, false, entry(2, "", 1000).lines()))).isNotEqualTo(second);
  }

  @Test
  void ecritLeFichierDesEcritures() {
    var file = new String(Fec.write(List.of(new Fec.Row("VE", "Ventes", 12, DAY, "411", "Clients", "FA-1", "Façade\t“été”\n2 €", 123_456, 0, "AB", DAY, DAY), new Fec.Row("VE", "Ventes", 12, DAY, "706", "Prestations", "FA-1", "Façade", 0, 5, null, null, DAY))), java.nio.charset.Charset.forName("ISO-8859-15")).split("\r\n");
    assertThat(file[0].split("\t")).hasSize(18);
    assertThat(file[1]).isEqualTo("VE\tVentes\t12\t20260301\t411\tClients\t\t\tFA-1\t20260301\tFaçade \"été\" 2 €\t1234,56\t0,00\tAB\t20260301\t20260301\t\t");
    assertThat(file[2].split("\t", -1)).hasSize(18).contains("0,05");
    assertThat(Fec.validSiren("732829320")).isTrue();
    assertThat(Fec.validSiren("732829321")).isFalse();
  }

  @Test
  void lesLettresSeSuivent() {
    String letter = null;
    var seen = new HashSet<String>();
    for (int i = 0; i < 800; i++) assertThat(seen.add(letter = Letters.after(letter))).isTrue();
    assertThat(Letters.after("Z")).isEqualTo("AA");
    assertThat(Letters.after("AZ")).isEqualTo("BA");
    assertThat(Letters.after("ZZ")).isEqualTo("AAA");
  }
}
