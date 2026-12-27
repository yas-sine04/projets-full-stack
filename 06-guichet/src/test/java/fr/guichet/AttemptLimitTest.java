package fr.guichet;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

@TestPropertySource(properties = "guichet.attempts-per-minute=3")
class AttemptLimitTest extends IntegrationTest {
  @Test
  void bloqueLesEssaisRepetesAvecUnePageLisible() {
    var browser = new Browser();
    browser.get("/connexion");
    // Dix envois débordent la limite même si une nouvelle minute commence au milieu.
    var replies = IntStream.range(0, 10).mapToObj(i -> browser.post("/connexion", Map.of("email", "x@example.test", "password", "faux"))).toList();
    assertThat(replies.getFirst().body()).contains("Adresse ou mot de passe incorrect");
    assertThat(replies.stream().filter(r -> r.statusCode() == 429)).isNotEmpty().allSatisfy(r -> assertThat(r.body()).contains("Trop de tentatives"));
  }
}
