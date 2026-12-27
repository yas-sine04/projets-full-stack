package fr.folio.bank;

import java.io.StringReader;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;

/** Lit un relevé OFX, CAMT.053 ou CSV, reconnu à son contenu. */
public final class StatementReader {
  private static final int MAX_ROWS = 20_000;
  private static final long MAX_AMOUNT = 10_000_000_000_000L;
  private static final Pattern OFX_TAG = Pattern.compile("<([A-Z0-9.]+)>([^<\\r\\n]*)|<(/[A-Z0-9.]+)>", Pattern.CASE_INSENSITIVE);

  private record Raw(LocalDate day, String label, long amount, String bankId) {}

  private StatementReader() {}

  public static Statement read(byte[] file) throws StatementException {
    var text = decode(file);
    var head = text.substring(0, Math.min(4_000, text.length())).toUpperCase(Locale.ROOT);
    var statement = head.contains("<OFX>") ? ofx(text) : head.contains("CAMT.053") ? camt(text) : csv(text);
    if (statement.rows().isEmpty()) throw new StatementException("Aucune opération dans ce fichier.");
    if (statement.rows().size() > MAX_ROWS) throw new StatementException("Relevé trop long : " + MAX_ROWS + " opérations au plus.");
    return statement;
  }

  private static String decode(byte[] file) {
    try {
      var text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(file)).toString();
      return text.startsWith("\uFEFF") ? text.substring(1) : text;
    } catch (CharacterCodingException e) {
      return new String(file, Charset.forName("windows-1252"));
    }
  }

  /** L'identifiant de la banque ne suffit pas toujours : certaines le réutilisent, le CSV n'en a pas. */
  private static Statement statement(List<Raw> raws, Long balance, LocalDate balanceDay) {
    var seen = new HashMap<String, Integer>();
    var rows = new ArrayList<Statement.Row>();
    for (var r : raws) {
      if (r.amount == 0) continue;
      var label = r.label.replaceAll("[\\p{Cntrl}\\s]+", " ").strip();
      if (label.length() > 200) label = label.substring(0, 200);
      var key = r.day + "|" + r.amount + "|" + (r.bankId.isBlank() ? label.toLowerCase(Locale.ROOT) : "#" + r.bankId.strip());
      // Deux achats identiques le même jour sont deux opérations.
      rows.add(new Statement.Row(r.day, label.isEmpty() ? "Sans libellé" : label, r.amount, key + "|" + seen.merge(key, 1, Integer::sum)));
    }
    return new Statement(rows, balance, balance == null ? null : balanceDay);
  }

  // OFX : une balise par information, souvent sans balise fermante

  private static Statement ofx(String text) throws StatementException {
    var rows = new ArrayList<Raw>();
    HashMap<String, String> current = null;
    Long balance = null;
    LocalDate balanceDay = null;
    boolean inBalance = false;
    var matcher = OFX_TAG.matcher(text);
    while (matcher.find()) {
      if (matcher.group(3) != null) {
        if (matcher.group(3).equalsIgnoreCase("/STMTTRN") && current != null) {
          rows.add(ofxRow(current));
          current = null;
        }
        if (matcher.group(3).equalsIgnoreCase("/LEDGERBAL")) inBalance = false;
        continue;
      }
      var name = matcher.group(1).toUpperCase(Locale.ROOT);
      var value = matcher.group(2).strip().replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&");
      if (name.equals("STMTTRN")) {
        if (current != null) rows.add(ofxRow(current));
        current = new HashMap<>();
      } else if (name.equals("LEDGERBAL")) {
        inBalance = true;
      } else if (inBalance && name.equals("BALAMT")) {
        balance = decimal(value);
      } else if (inBalance && name.equals("DTASOF")) {
        balanceDay = ofxDay(value);
      } else if (current != null) {
        current.put(name, value);
      }
    }
    // Un relevé téléchargé à moitié ne doit pas passer pour complet.
    if (current != null || !text.toUpperCase(Locale.ROOT).contains("</OFX>")) throw new StatementException("Fichier OFX coupé avant la fin.");
    return statement(rows, balanceDay == null ? null : balance, balanceDay);
  }

  private static Raw ofxRow(HashMap<String, String> tags) throws StatementException {
    var name = tags.getOrDefault("NAME", "");
    var memo = tags.getOrDefault("MEMO", "");
    return new Raw(ofxDay(tags.getOrDefault("DTPOSTED", "")), memo.contains(name) ? memo : (name + " " + memo).strip(), decimal(tags.getOrDefault("TRNAMT", "")), tags.getOrDefault("FITID", ""));
  }

  private static LocalDate ofxDay(String text) throws StatementException {
    if (text.length() < 8) throw new StatementException("Date illisible : « " + shorten(text) + " ».");
    return day(text.substring(0, 4) + "-" + text.substring(4, 6) + "-" + text.substring(6, 8));
  }

  // CAMT.053 : relevé XML européen

  private static Statement camt(String text) throws StatementException {
    var factory = XMLInputFactory.newDefaultFactory();
    factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
    factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
    var rows = new ArrayList<Raw>();
    Long balance = null;
    LocalDate balanceDay = null;
    try {
      var reader = factory.createXMLStreamReader(new StringReader(text));
      var path = new ArrayList<String>();
      var tags = new HashMap<String, String>();
      while (reader.hasNext()) {
        switch (reader.next()) {
          case XMLStreamConstants.START_ELEMENT -> {
            path.add(reader.getLocalName());
            if (reader.getLocalName().equals("Ntry") || reader.getLocalName().equals("Bal")) tags.clear();
          }
          case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA -> {
            int from = Math.max(path.lastIndexOf("Ntry"), path.lastIndexOf("Bal"));
            if (from >= 0) tags.merge(String.join("/", path.subList(from + 1, path.size())), reader.getText(), String::concat);
          }
          case XMLStreamConstants.END_ELEMENT -> {
            var name = path.removeLast();
            if (name.equals("Ustrd")) tags.merge("NtryDtls/TxDtls/RmtInf/Ustrd", " ", String::concat);
            if (name.equals("Ntry")) {
              var label = first(tags, "NtryDtls/TxDtls/RmtInf/Ustrd", "AddtlNtryInf", "NtryDtls/TxDtls/AddtlTxInf", "NtryDtls/TxDtls/RltdPties/Cdtr/Nm", "NtryDtls/TxDtls/RltdPties/Dbtr/Nm");
              rows.add(new Raw(day(first(tags, "BookgDt/Dt", "BookgDt/DtTm", "ValDt/Dt")), label, camtAmount(tags), first(tags, "AcctSvcrRef")));
            } else if (name.equals("Bal") && first(tags, "Tp/CdOrPrtry/Cd").equals("CLBD")) {
              balance = camtAmount(tags);
              balanceDay = day(first(tags, "Dt/Dt", "Dt/DtTm"));
            }
          }
          default -> {}
        }
      }
    } catch (XMLStreamException e) {
      throw new StatementException("Fichier CAMT.053 abîmé.");
    }
    return statement(rows, balance, balanceDay);
  }

  private static String first(HashMap<String, String> tags, String... names) {
    for (var name : names) if (!tags.getOrDefault(name, "").isBlank()) return tags.get(name).strip();
    return "";
  }

  private static long camtAmount(HashMap<String, String> tags) throws StatementException {
    long amount = decimal(first(tags, "Amt"));
    return first(tags, "CdtDbtInd").equals("DBIT") ? -amount : amount;
  }

  // CSV : chaque banque a le sien, mais toutes nomment leurs colonnes

  private static Statement csv(String text) throws StatementException {
    var separator = List.of(';', '\t', ',').stream().max(java.util.Comparator.comparingLong(c -> text.lines().limit(20).mapToLong(l -> l.chars().filter(x -> x == c).count()).sum())).orElseThrow();
    var lines = cells(text, separator);
    int header = -1;
    int day = -1, label = -1, amount = -1, debit = -1, credit = -1;
    for (int i = 0; i < Math.min(30, lines.size()) && header < 0; i++) {
      day = label = amount = debit = credit = -1;
      var names = lines.get(i).stream().map(StatementReader::plain).toList();
      for (int c = 0; c < names.size(); c++) {
        var name = names.get(c);
        if (day < 0 && name.startsWith("date")) day = c;
        else if (label < 0 && name.matches("(libelle|description|operation|intitule|communication|motif).*")) label = c;
        else if (amount < 0 && name.startsWith("montant") || name.equals("amount")) amount = c;
        else if (debit < 0 && name.startsWith("debit")) debit = c;
        else if (credit < 0 && name.startsWith("credit")) credit = c;
      }
      if (day >= 0 && label >= 0 && (amount >= 0 || debit >= 0 && credit >= 0)) header = i;
    }
    if (header < 0) throw new StatementException("Colonnes introuvables. Le fichier doit avoir une ligne de titres avec la date, le libellé et le montant (ou débit et crédit).");
    var rows = new ArrayList<Raw>();
    for (int i = header + 1; i < lines.size(); i++) {
      var cells = lines.get(i);
      if (cells.size() <= Math.max(day, label) || cells.get(day).isBlank()) continue; // ligne vide ou de total
      try {
        long value;
        if (amount >= 0) {
          value = amount(cell(cells, amount), "montant");
        } else {
          var out = cell(cells, debit);
          var in = cell(cells, credit);
          // Le débit est écrit tantôt « 12,50 », tantôt « -12,50 ».
          value = (in.isBlank() ? 0 : amount(in, "crédit")) - (out.isBlank() ? 0 : Math.abs(amount(out, "débit")));
        }
        rows.add(new Raw(day(cells.get(day)), cells.get(label), value, ""));
      } catch (StatementException e) {
        throw new StatementException("Ligne " + (i + 1) + " : " + e.getMessage());
      }
    }
    return statement(rows, null, null);
  }

  private static String cell(List<String> cells, int at) {
    return at < cells.size() ? cells.get(at) : "";
  }

  private static String plain(String text) {
    return Normalizer.normalize(text, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT).strip();
  }

  private static List<List<String>> cells(String text, char separator) {
    var lines = new ArrayList<List<String>>();
    var line = new ArrayList<String>();
    var cell = new StringBuilder();
    boolean quoted = false;
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (quoted) {
        if (c != '"') cell.append(c);
        else if (i + 1 < text.length() && text.charAt(i + 1) == '"') cell.append(text.charAt(++i));
        else quoted = false;
      } else if (c == '"' && cell.isEmpty()) {
        quoted = true;
      } else if (c == separator || c == '\n') {
        line.add(cell.toString().strip());
        cell.setLength(0);
        if (c == '\n') {
          lines.add(line);
          line = new ArrayList<>();
        }
      } else {
        cell.append(c);
      }
    }
    line.add(cell.toString().strip());
    lines.add(line);
    return lines;
  }

  // Dates et montants

  static LocalDate day(String text) throws StatementException {
    try {
      var iso = Pattern.compile("(\\d{4})-(\\d{2})-(\\d{2})(T.*)?").matcher(text.strip());
      LocalDate day = null;
      if (iso.matches()) day = LocalDate.of(Integer.parseInt(iso.group(1)), Integer.parseInt(iso.group(2)), Integer.parseInt(iso.group(3)));
      var french = Pattern.compile("(\\d{1,2})[/.-](\\d{1,2})[/.-](\\d{4}|\\d{2})").matcher(text.strip());
      if (french.matches()) {
        int year = Integer.parseInt(french.group(3));
        day = LocalDate.of(year < 100 ? 2000 + year : year, Integer.parseInt(french.group(2)), Integer.parseInt(french.group(1)));
      }
      if (day != null && day.getYear() >= 1990 && day.getYear() < 2100) return day;
    } catch (DateTimeException e) {
      // même message qu'une date mal écrite
    }
    throw new StatementException("Date illisible : « " + shorten(text) + " ».");
  }

  /** En centimes. Le dernier point ou la dernière virgule, suivi d'un ou deux chiffres, sépare les centimes. */
  static long amount(String text, String what) throws StatementException {
    var clean = text.replaceAll("[\\s\\u00A0\\u202F'€]|EUR", "").replace('\u2212', '-');
    int dot = Math.max(clean.lastIndexOf(','), clean.lastIndexOf('.'));
    boolean decimals = dot >= 0 && clean.length() - dot <= 3 || dot >= 0 && clean.indexOf(clean.charAt(dot)) == dot && clean.length() - dot != 4;
    var number = decimals ? clean.substring(0, dot).replaceAll("[.,]", "") + "." + clean.substring(dot + 1) : clean.replaceAll("[.,]", "");
    return cents(number, text, what);
  }

  /** Dans un format normalisé, un seul signe est possible, et c'est celui des centimes : « 100.000 » vaut cent. */
  private static long decimal(String text) throws StatementException {
    return cents(text.strip().replace(',', '.'), text, "opération");
  }

  private static long cents(String number, String text, String what) throws StatementException {
    if (number.matches("[+-]?\\d{1,14}(\\.\\d{0,8})?")) {
      try {
        long cents = new BigDecimal(number.endsWith(".") ? number + "0" : number).movePointRight(2).longValueExact();
        if (Math.abs(cents) <= MAX_AMOUNT) return cents;
      } catch (ArithmeticException e) {
        // plus de deux décimales
      }
    }
    throw new StatementException("Montant illisible (" + what + ") : « " + shorten(text) + " ».");
  }

  private static String shorten(String text) {
    return text.length() > 30 ? text.substring(0, 30) + "…" : text;
  }
}
