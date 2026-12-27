package fr.folio.web;

import fr.folio.core.ApiException;
import fr.folio.store.Accounts;
import fr.folio.store.Banking;
import fr.folio.store.Books;
import fr.folio.store.Entries;
import fr.folio.store.Entries.Draft;
import fr.folio.store.Entries.LineInput;
import fr.folio.store.Ledger;
import fr.folio.store.Role;
import fr.folio.store.Years;
import io.micronaut.context.annotation.Requires;
import io.micronaut.runtime.event.annotation.EventListener;
import io.micronaut.runtime.server.event.ServerStartupEvent;
import jakarta.inject.Singleton;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** Deux comptes et la comptabilité d'un petit atelier : une année close, et l'année en cours jusqu'à aujourd'hui. */
@Singleton
@Requires(property = "folio.demo-data", value = "true")
class DemoData {
  private static final String PASSWORD = "demo-folio-2026";
  private static final List<String> CLIENTS = List.of("Hôtel des Halles", "Café Miro", "Mme Lenoir", "Librairie Brume", "École du Port");

  private final Accounts accounts;
  private final Books books;
  private final Entries entries;
  private final Years years;
  private final Ledger ledger;
  private final Banking banking;

  DemoData(Accounts accounts, Books books, Entries entries, Years years, Ledger ledger, Banking banking) {
    this.accounts = accounts;
    this.books = books;
    this.entries = entries;
    this.years = years;
    this.ledger = ledger;
    this.banking = banking;
  }

  @EventListener
  void create(ServerStartupEvent event) {
    long me;
    try {
      me = accounts.register("demo@demo.test", "Camille", PASSWORD).id();
    } catch (ApiException e) {
      return; // déjà créées
    }
    accounts.register("alex@demo.test", "Alex", PASSWORD);
    var today = LocalDate.now();
    int last = today.getYear() - 1;
    long book = books.create(me, "Atelier Filoche", "123456782", LocalDate.of(last, 1, 1), LocalDate.of(last, 12, 31));
    books.setMember(book, me, "alex@demo.test", Role.READER);
    long year = books.get(book, me).years().getFirst().id();
    var ids = new ArrayList<Long>();
    var bank = new ArrayList<String>();
    ids.add(add(book, me, "BQ", LocalDate.of(last, 1, 2), "", "Apport de départ", line("512", 800_000), line("101", -800_000)));
    bank.add(row(LocalDate.of(last, 1, 2), "VIR APPORT CAMILLE", 800_000));
    ids.add(add(book, me, "AC", LocalDate.of(last, 1, 15), "F-0098", "Machine à coudre industrielle", line("2154", 240_000), line("44562", 48_000), line("512", -288_000)));
    bank.add(row(LocalDate.of(last, 1, 16), "CB COUTURE PRO F-0098", -288_000));
    for (int m = 1; m <= 12; m++) month(book, me, LocalDate.of(last, m, 1), LocalDate.of(last, 12, 31), ids, bank);
    ids.add(add(book, me, "OD", LocalDate.of(last, 12, 31), "", "Amortissement de la machine", line("681", 48_000), line("28154", -48_000)));
    settle(book, me, year, ids, bank);
    years.close(book, me, year);

    year = books.get(book, me).years().getFirst().id();
    ids.clear();
    bank.clear();
    for (int m = 1; m <= today.getMonthValue(); m++) month(book, me, LocalDate.of(today.getYear(), m, 1), today, ids, bank);
    // Le dernier mois reste à traiter : deux brouillons, et des opérations que seule la banque connaît.
    int left = Math.min(2, ids.size() - 1);
    var done = ids.subList(0, ids.size() - left);
    if (today.getDayOfYear() > 4) {
      bank.add(row(today.minusDays(3), "CB SNCF INTERNET", -6_480));
      bank.add(row(today.minusDays(1), "PRLV SEPA ASSUR ATELIER", -3_890));
    }
    if (!done.isEmpty()) settle(book, me, year, done, bank);
  }

  private void month(long book, long me, LocalDate first, LocalDate until, List<Long> ids, List<String> bank) {
    int m = first.getMonthValue();
    var name = CLIENTS.get(m % CLIENTS.size());
    var bill = "FA-" + first.getYear() + "-" + (100 + m);
    long sale = 180_000 + m * 7_300 % 61_000;
    long power = 9_000 + m * 1_730 % 5_000;
    long cloth = 32_000 + m * 3_100 % 17_000;
    if (!first.plusDays(2).isAfter(until)) {
      ids.add(add(book, me, "BQ", first.plusDays(2), "", "Loyer de l'atelier", line("613", 65_000), line("512", -65_000)));
      bank.add(row(first.plusDays(4), "PRLV SEPA SCI DES TANNEURS", -65_000));
    }
    if (!first.plusDays(5).isAfter(until)) {
      ids.add(add(book, me, "AC", first.plusDays(5), "T-" + (400 + m), "Tissus Morel", line("601", cloth), line("44566", cloth / 5), line("401", -cloth - cloth / 5)));
      ids.add(add(book, me, "BQ", first.plusDays(5), "T-" + (400 + m), "Règlement Tissus Morel", line("401", cloth + cloth / 5), line("512", -cloth - cloth / 5)));
      bank.add(row(first.plusDays(6), "VIR TISSUS MOREL", -cloth - cloth / 5));
    }
    if (!first.plusDays(11).isAfter(until)) {
      ids.add(add(book, me, "BQ", first.plusDays(11), "", "Électricité", line("6061", power), line("44566", power / 5), line("512", -power - power / 5)));
      bank.add(row(first.plusDays(12), "PRLV SEPA ENERGIE VERTE", -power - power / 5));
    }
    if (!first.plusDays(14).isAfter(until)) ids.add(add(book, me, "VE", first.plusDays(14), bill, name, line("411", sale + sale / 5), line("706", -sale), line("44571", -sale / 5)));
    if (!first.plusDays(24).isAfter(until) && m != 11) {
      ids.add(add(book, me, "BQ", first.plusDays(24), bill, "Règlement " + name, line("512", sale + sale / 5), line("411", -sale - sale / 5)));
      bank.add(row(first.plusDays(25), "VIR " + name, sale + sale / 5));
    }
    if (!first.plusDays(27).isAfter(until)) ids.add(add(book, me, "OD", first.plusDays(27), "", "Rémunération de Camille", line("108", 95_000), line("512", -95_000)));
    if (!first.plusDays(27).isAfter(until)) bank.add(row(first.plusDays(27), "VIR CAMILLE", -95_000));
  }

  private void settle(long book, long me, long year, List<Long> ids, List<String> bank) {
    entries.post(book, me, year, ids);
    banking.load(book, me, "512", ("Date;Libellé;Montant\n" + String.join("\n", bank)).getBytes(StandardCharsets.UTF_8));
    banking.matchSure(book, me, "512");
    // Les loyers et salaires, tous du même montant, laissent un doute : la date départage.
    for (var w : banking.state(book, me, "512").waiting()) if (w.proposal().size() == 1) banking.match(book, me, "512", w.line().id(), List.of(w.proposal().getFirst().id()));
    for (var tiers : List.of("401", "411")) {
      var groups = ledger.get(book, me, year, tiers, false).suggestions();
      if (!groups.isEmpty()) ledger.letter(book, me, year, tiers, groups);
    }
  }

  private long add(long book, long me, String journal, LocalDate day, String piece, String label, LineInput... lines) {
    return entries.create(book, me, new Draft(journal, day, piece, label, List.of(lines), null, null)).id();
  }

  /** Positif au débit, négatif au crédit. */
  private static LineInput line(String account, long amount) {
    return new LineInput(account, "", Math.max(0, amount), Math.max(0, -amount));
  }

  private static String row(LocalDate day, String label, long amount) {
    return day + ";" + label + ";" + java.math.BigDecimal.valueOf(amount, 2).toPlainString();
  }
}
