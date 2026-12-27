package fr.folio.bank;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class StatementReaderTest {
  static final String OFX = """
      OFXHEADER:100
      DATA:OFXSGML

      <OFX><BANKMSGSRSV1><STMTTRNRS><STMTRS><CURDEF>EUR
      <BANKTRANLIST><DTSTART>20260301
      <STMTTRN><TRNTYPE>DEBIT<DTPOSTED>20260302120000<TRNAMT>-45.90<FITID>A1<NAME>PRLV EDF<MEMO>Facture mars &amp; avril</STMTTRN>
      <STMTTRN><TRNTYPE>CREDIT<DTPOSTED>20260305<TRNAMT>+1200,00<FITID>A2<NAME>VIR DUPONT</STMTTRN>
      </BANKTRANLIST><LEDGERBAL><BALAMT>3154.10<DTASOF>20260331</LEDGERBAL></STMTRS></STMTTRNRS></BANKMSGSRSV1></OFX>
      """;
  static final String CAMT = """
      <?xml version="1.0" encoding="UTF-8"?><Document xmlns="urn:iso:std:iso:20022:tech:xsd:camt.053.001.08"><BkToCstmrStmt><Stmt>
      <Bal><Tp><CdOrPrtry><Cd>OPBD</Cd></CdOrPrtry></Tp><Amt Ccy="EUR">2000.00</Amt><CdtDbtInd>CRDT</CdtDbtInd><Dt><Dt>2026-03-01</Dt></Dt></Bal>
      <Bal><Tp><CdOrPrtry><Cd>CLBD</Cd></CdOrPrtry></Tp><Amt Ccy="EUR">12.500</Amt><CdtDbtInd>DBIT</CdtDbtInd><Dt><Dt>2026-03-31</Dt></Dt></Bal>
      <Ntry><Amt Ccy="EUR">45.9</Amt><CdtDbtInd>DBIT</CdtDbtInd><BookgDt><Dt>2026-03-02</Dt></BookgDt><AcctSvcrRef>R1</AcctSvcrRef><NtryDtls><TxDtls><RmtInf><Ustrd>PRLV EDF</Ustrd><Ustrd>mars</Ustrd></RmtInf></TxDtls></NtryDtls></Ntry>
      </Stmt></BkToCstmrStmt></Document>""";

  private static Statement read(String text) throws StatementException {
    return StatementReader.read(text.getBytes(StandardCharsets.UTF_8));
  }

  @Test
  void litOfxEtCamt() throws StatementException {
    var ofx = read(OFX);
    assertThat(ofx.rows()).extracting(Statement.Row::label, Statement.Row::amount).containsExactly(org.assertj.core.groups.Tuple.tuple("PRLV EDF Facture mars & avril", -4590L), org.assertj.core.groups.Tuple.tuple("VIR DUPONT", 120_000L));
    assertThat(ofx.balance()).isEqualTo(315_410);
    var camt = read(CAMT);
    assertThat(camt.rows()).singleElement().satisfies(r -> {
      assertThat(r.label()).isEqualTo("PRLV EDF mars");
      assertThat(r.amount()).isEqualTo(-4590);
      assertThat(r.day()).isEqualTo(LocalDate.of(2026, 3, 2));
    });
    assertThat(camt.balance()).as("12.500 vaut douze euros cinquante").isEqualTo(-1250);
  }

  @Test
  void litLesCsvDesBanques() throws StatementException {
    var one = StatementReader.read("Compte n° 123;;\r\nSolde : 12,00;;\r\n\r\nDate opération;Libellé;Débit euros;Crédit euros\r\n02/03/2026;\"CB CAFÉ; \"\"BAR\"\"\";1\u00A0234,56;\r\n3/3/26;VIREMENT;;+10,5\r\n;;Total;\r\n".getBytes(Charset.forName("windows-1252")));
    assertThat(one.rows()).extracting(Statement.Row::label).containsExactly("CB CAFÉ; \"BAR\"", "VIREMENT");
    assertThat(one.rows()).extracting(Statement.Row::amount).containsExactly(-123_456L, 1_050L);
    var two = read("Date,Description,Amount\n2026-03-02,Coffee,\"-1,234.50\"\n2026-03-02,Coffee,\"-1,234.50\"\n2026-03-04,Rent,-800\n");
    assertThat(two.rows()).extracting(Statement.Row::amount).containsExactly(-123_450L, -123_450L, -80_000L);
    assertThat(two.rows().stream().map(Statement.Row::id).distinct()).as("deux achats identiques sont deux opérations").hasSize(3);
  }

  @Test
  void expliqueCeQuiNeVaPas() {
    assertThatThrownBy(() -> read("Date;Libellé;Montant\n02/03/2026;a;1\n31/02/2026;b;2")).hasMessage("Ligne 3 : Date illisible : « 31/02/2026 ».");
    assertThatThrownBy(() -> read("Date;Libellé;Montant\n02/03/2026;a;douze")).hasMessageContaining("Ligne 2 : Montant illisible");
    assertThatThrownBy(() -> read("bonjour")).hasMessageContaining("Colonnes introuvables");
    assertThatThrownBy(() -> read("Date;Libellé;Montant\n")).hasMessageContaining("Aucune opération");
    assertThatThrownBy(() -> read(OFX.substring(0, 400))).hasMessageContaining("coupé");
    assertThatThrownBy(() -> read(CAMT.replace("<?xml version=\"1.0\" encoding=\"UTF-8\"?>", "<!DOCTYPE d [<!ENTITY x SYSTEM \"file:///etc/hostname\">]>").replace("PRLV EDF", "&x;"))).isInstanceOf(StatementException.class);
  }

  /** Un fichier abîmé est lu ou refusé avec un message, jamais autre chose. */
  @Test
  void neTombeJamaisEnPanne() {
    var random = new Random(3);
    for (int i = 0; i < 6_000; i++) {
      var bytes = List.of(OFX, CAMT, "Date;Libellé;Débit;Crédit\n02/03/2026;\"a\";1,2;\n02/03/2026;b;;3\n").get(i % 3).getBytes(StandardCharsets.UTF_8);
      for (int k = random.nextInt(6); k >= 0; k--) bytes[random.nextInt(bytes.length)] = (byte) random.nextInt(256);
      if (random.nextInt(4) == 0) bytes = java.util.Arrays.copyOf(bytes, random.nextInt(bytes.length));
      try {
        assertThat(StatementReader.read(bytes).rows()).isNotEmpty();
      } catch (StatementException e) {
        assertThat(e.getMessage()).isNotBlank();
      }
    }
  }
}
