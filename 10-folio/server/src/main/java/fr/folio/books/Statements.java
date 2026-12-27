package fr.folio.books;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/** Bilan et compte de résultat simplifiés, tirés des totaux de chaque compte. */
public final class Statements {
  /** Totaux d'un compte, en centimes. */
  public record Total(long id, String number, String name, long debit, long credit) {
    public long balance() {
      return debit - credit;
    }
  }

  public record Item(String number, String name, long amount) {}

  public record Section(String name, List<Item> items, long total) {}

  /** Actif et passif ont toujours le même total, résultat compris. */
  public record Report(List<Section> assets, List<Section> liabilities, long balanceTotal, List<Section> income, List<Section> expenses, long incomeTotal, long expenseTotal, long result) {}

  private Statements() {}

  /** Bénéfice s'il est positif, perte sinon. */
  public static long result(List<Total> totals) {
    return -totals.stream().filter(t -> t.number.charAt(0) >= '6').mapToLong(Total::balance).sum();
  }

  public static Report report(List<Total> totals) {
    long result = result(totals);
    // Un compte de tiers ou de banque va du côté où penche son solde ; l'actif immobilisé et les stocks restent à l'actif,
    // amortissements déduits, et les capitaux restent au passif, même négatifs.
    var assets = sections(
        section("Immobilisations", totals, 1, t -> t.number.startsWith("2")),
        section("Stocks", totals, 1, t -> t.number.startsWith("3")),
        section("Créances", totals, 1, t -> t.number.startsWith("4") && t.balance() > 0),
        section("Trésorerie", totals, 1, t -> t.number.startsWith("5") && t.balance() > 0));
    var equity = new ArrayList<>(section("Capitaux propres", totals, -1, t -> t.number.compareTo("15") < 0).items);
    if (result != 0) equity.add(new Item("", result > 0 ? "Bénéfice de l'exercice" : "Perte de l'exercice", result));
    var liabilities = sections(
        new Section("Capitaux propres", equity, equity.stream().mapToLong(Item::amount).sum()),
        section("Provisions", totals, -1, t -> t.number.startsWith("15")),
        section("Emprunts", totals, -1, t -> t.number.compareTo("16") >= 0 && t.number.compareTo("2") < 0),
        section("Dettes", totals, -1, t -> t.number.startsWith("4") && t.balance() < 0),
        section("Découverts", totals, -1, t -> t.number.startsWith("5") && t.balance() < 0));
    var income = sections(section("Exploitation", totals, -1, t -> t.number.matches("7[0-5].*|78.*|79.*")), section("Financier", totals, -1, t -> t.number.startsWith("76")), section("Exceptionnel", totals, -1, t -> t.number.startsWith("77")));
    var expenses = sections(section("Exploitation", totals, 1, t -> t.number.matches("6[0-5].*|68.*")), section("Financier", totals, 1, t -> t.number.startsWith("66")), section("Exceptionnel", totals, 1, t -> t.number.startsWith("67")), section("Impôt sur les bénéfices", totals, 1, t -> t.number.startsWith("69")));
    return new Report(assets, liabilities, sum(assets), income, expenses, sum(income), sum(expenses), result);
  }

  private static Section section(String name, List<Total> totals, int sign, Predicate<Total> wanted) {
    var items = totals.stream().filter(wanted).filter(t -> t.balance() != 0).map(t -> new Item(t.number, t.name, sign * t.balance())).toList();
    return new Section(name, items, items.stream().mapToLong(Item::amount).sum());
  }

  private static List<Section> sections(Section... all) {
    return java.util.Arrays.stream(all).filter(s -> !s.items.isEmpty()).toList();
  }

  private static long sum(List<Section> sections) {
    return sections.stream().mapToLong(Section::total).sum();
  }
}
