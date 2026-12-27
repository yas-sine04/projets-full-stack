package fr.folio.bank;

import java.time.LocalDate;
import java.util.List;

/** Relevé bancaire. balance, le solde de fin en centimes, est null si le fichier ne le donne pas. */
public record Statement(List<Row> rows, Long balance, LocalDate balanceDay) {
  /** id : le même pour la même opération dans un autre fichier. */
  public record Row(LocalDate day, String label, long amount, String id) {}
}
