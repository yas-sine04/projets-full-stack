package fr.loupe.index;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class AnalyzerTest {
  private static List<String> terms(String text) {
    return Analyzer.analyze(text).stream().map(Analyzer.Token::term).toList();
  }

  @Test
  void rapprocheLesFormesDUnMot() {
    for (var family : List.of("cheval chevaux", "facture factures facturer facturée facturées", "national nationale nationaux nationales", "travail travaux", "eau eaux", "œuvre oeuvres ŒUVRE", "chat chats", "note notes noter", "été étés", "adresse adresses adresser", "bureau bureaux", "bail baux", "porte portes porter portée")) {
      assertThat(terms(family).stream().distinct()).as(family).hasSize(1);
    }
    for (var pair : List.of("mer mère", "loyer loi", "avion avis", "conte compte", "poste postal")) assertThat(terms(pair).stream().distinct()).as(pair).hasSize(2);
  }

  @Test
  void ignoreLesMotsVidesMaisPasLeurPlace() {
    var tokens = Analyzer.analyze("L'état des lieux d’entrée");
    assertThat(tokens).extracting(Analyzer.Token::position).containsExactly(0, 2, 3);
    assertThat(tokens).extracting(Analyzer.Token::word).containsExactly("état", "lieux", "entrée");
  }

  @Test
  void litLesTextesMalEncodesDesPdf() {
    // Accent séparé de sa lettre, ligature « ﬁ ».
    var text = "re\u0301sume\u0301 \uFB01nal";
    assertThat(terms(text)).isEqualTo(terms("résumé final"));
    assertThat(Analyzer.analyze(text).getFirst().end()).isEqualTo(8);
  }

  @Test
  void neReduitPasLesNumeros() {
    assertThat(terms("FR76 2024 n°12.50 B2Bs")).containsExactly("fr76", "2024", "n", "12", "50", "b2bs");
  }
}
