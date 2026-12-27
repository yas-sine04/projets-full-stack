package fr.loupe.index;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class HighlighterTest {
  private static String show(String text, String query) {
    var result = new StringBuilder(text);
    for (var m : Highlighter.marks(text, Query.parse(query), Segment.BODY).reversed()) result.insert(m.end(), ']').insert(m.start(), '[');
    return result.toString();
  }

  @Test
  void surligneCeQuiARepondu() {
    assertThat(show("L'état des lieux, puis les lieux.", "\"état des lieux\"")).isEqualTo("L'[état des lieux], puis les lieux.");
    assertThat(show("Les Factures payées", "facture -payée")).isEqualTo("Les [Factures] payées");
    assertThat(show("facturation du loyer", "fact* loyers titre:du")).isEqualTo("[facturation] du [loyer]");
    assertThat(show("bail bail commercial", "\"bail commercial\" bail")).isEqualTo("[bail] [bail commercial]");
  }

  @Test
  void choisitLePassageLePlusRiche() {
    var text = "loyer " + "rien ".repeat(200) + "le loyer et les charges sont dus " + "rien ".repeat(200);
    var snippet = Highlighter.snippet(text, Highlighter.marks(text, Query.parse("loyer charges"), Segment.BODY), 120);
    assertThat(snippet.text()).contains("le loyer et les charges").hasSizeLessThanOrEqualTo(120).startsWith("rien").endsWith("rien");
    assertThat(snippet.marks().stream().map(m -> snippet.text().substring(m.start(), m.end()))).containsExactly("loyer", "charges");
    assertThat(text.substring(snippet.offset())).startsWith(snippet.text());
    assertThat(Highlighter.snippet("court", List.of(), 100).text()).isEqualTo("court");
    assertThat(Highlighter.snippet("x".repeat(500), List.of(), 100).text()).hasSize(100);
  }
}
