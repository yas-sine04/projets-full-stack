package fr.folio.books;

import java.math.BigDecimal;
import java.nio.charset.Charset;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;

/** Fichier des écritures comptables demandé par l'administration : les 18 champs de l'article A47 A-1 du LPF. */
public final class Fec {
  private static final Charset LATIN9 = Charset.forName("ISO-8859-15");
  private static final DateTimeFormatter DAY = DateTimeFormatter.BASIC_ISO_DATE;
  private static final String HEADER = "JournalCode\tJournalLib\tEcritureNum\tEcritureDate\tCompteNum\tCompteLib\tCompAuxNum\tCompAuxLib\tPieceRef\tPieceDate\tEcritureLib\tDebit\tCredit\tEcritureLet\tDateLet\tValidDate\tMontantdevise\tIdevise\r\n";

  public record Row(String journal, String journalName, int number, LocalDate day, String account, String accountName, String piece, String label, long debit, long credit, String letter, LocalDate letterDay, LocalDate posted) {}

  private Fec() {}

  public static byte[] write(List<Row> rows) {
    var out = new StringBuilder(HEADER);
    for (var r : rows) {
      out.append(String.join("\t", clean(r.journal), clean(r.journalName), Integer.toString(r.number), DAY.format(r.day), clean(r.account), clean(r.accountName), "", "", clean(r.piece), DAY.format(r.day),
          clean(r.label), amount(r.debit), amount(r.credit), r.letter == null ? "" : r.letter, r.letterDay == null ? "" : DAY.format(r.letterDay), DAY.format(r.posted), "", "")).append("\r\n");
    }
    return out.toString().getBytes(LATIN9);
  }

  private static String amount(long cents) {
    return BigDecimal.valueOf(cents, 2).toPlainString().replace('.', ',');
  }

  /** Ni tabulation ni retour à la ligne dans un champ, et des guillemets que l'alphabet du fichier connaît. */
  private static String clean(String text) {
    return text.replaceAll("\\p{Cntrl}+", " ").replace('’', '\'').replace('“', '"').replace('”', '"').replace('–', '-').replace('—', '-').replace('\u202F', ' ').strip();
  }

  /** Le SIREN porte une clé de contrôle (Luhn). */
  public static boolean validSiren(String siren) {
    if (!siren.matches("[0-9]{9}")) return false;
    int sum = 0;
    for (int i = 0; i < 9; i++) {
      int d = (siren.charAt(i) - '0') * (i % 2 == 0 ? 1 : 2);
      sum += d > 9 ? d - 9 : d;
    }
    return sum % 10 == 0;
  }
}
