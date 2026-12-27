package fr.enclume.text;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class MarkdownTest {
  private static final Markdown.Context TICKET = new Markdown.Context("anna/projet", null, null);

  @Test
  void neLaissePasserAucunScript() {
    for (var attack : new String[] {"<script>alert(1)</script>", "<img src=x onerror=alert(1)>", "[a](javascript:alert(1))", "[a](JaVaScRiPt:alert(1))", "<javascript:alert(1)>", "[a](x \"\\\" onclick=alert(1)\")", "`<b>`", "| a |\n|---|\n| <b onclick=x> |"}) {
      var html = Markdown.html(attack, TICKET);
      assertThat(html).as(attack).doesNotContain("<script", "<img src=x", "<b", "href=\"java", "href=\"Java").doesNotContainPattern("<[^>]* on\\w+=(?!&)[^>\"]*>");
    }
  }

  @Test
  void relieTicketsPersonnesEtAdresses() {
    assertThat(Markdown.html("Voir #12, @ben et https://exemple.test/a?b=1.", TICKET))
        .isEqualTo("<p>Voir <a rel=\"nofollow\" href=\"/anna/projet/tickets/12\">#12</a>, <strong>@ben</strong> et <a rel=\"nofollow\" href=\"https://exemple.test/a?b=1\">https://exemple.test/a?b=1</a>.</p>\n");
    assertThat(Markdown.html("a#12 moi@ben.fr `#3`", TICKET)).doesNotContain("<a", "<strong");
    assertThat(Markdown.mentions("@ben, @anna-b et moi@exemple.test `@code`")).containsExactly("anna-b", "ben");
  }

  @Test
  void suitLesLiensRelatifsDUnFichier() {
    var context = new Markdown.Context("anna/projet", "feature/x", "docs");
    assertThat(Markdown.html("[a](../src/App.java) ![b](img/c.png) [c](#titre)", context)).contains("href=\"/anna/projet/fichier?ref=feature%2Fx&amp;path=src%2FApp.java\"",
        "src=\"/api/repos/anna/projet/raw?ref=feature%2Fx&amp;path=docs%2Fimg%2Fc.png\"", "href=\"#titre\"");
  }
}
