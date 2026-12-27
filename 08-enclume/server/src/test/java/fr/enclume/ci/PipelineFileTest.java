package fr.enclume.ci;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class PipelineFileTest {
  @Test
  void litUnFichierComplet() throws Exception {
    var steps = PipelineFile.parse("""
        image: alpine:3
        jobs:
          tests unitaires:
            script: [make, make test]
          paquet:
            image: registre.exemple.test:5000/outils/maven@sha256:abc
            needs: tests unitaires
            timeout: 30
            script: ./construire.sh
        """);
    assertThat(steps).containsExactly(
        new PipelineFile.Step("tests unitaires", "alpine:3", "make\nmake test", java.util.List.of(), 15),
        new PipelineFile.Step("paquet", "registre.exemple.test:5000/outils/maven@sha256:abc", "./construire.sh", java.util.List.of("tests unitaires"), 30));
  }

  @ParameterizedTest
  @CsvSource(delimiter = '|', textBlock = """
      jobs: [1                                                          | YAML illisible
      bonjour                                                           | Le fichier doit contenir des champs
      {image: a, jobs: {}}                                              | entre 1 et 50
      {jobs: {a: {script: x}}}                                          | n'a pas d'image
      {image: a, jobs: {a: {}}}                                         | n'a pas de « script »
      {image: a, jobs: {a: {script: x, etape: y}}}                      | champ inconnu : « etape »
      {image: a, jobs: {a: {script: x, needs: b}}}                      | attend « b », qui n'existe pas
      {image: a, jobs: {a: {script: x, needs: b}, b: {script: x, needs: a}, c: {script: x}}} | s'attendent mutuellement : a, b.
      {image: a, jobs: {a: {script: x, needs: a}}}                      | s'attendent mutuellement
      {image: --privileged, jobs: {a: {script: x}}}                     | image invalide
      {image: a, jobs: {a: {script: x, timeout: 500}}}                  | de 1 à 120
      {image: a, jobs: {a: {script: [{echo a: b}]}}}                    | mettez entre guillemets
      {image: a, jobs: {a: !!java.net.URL [http://x]}}                  | YAML illisible
      """)
  void expliqueCeQuiNeVaPas(String text, String message) {
    assertThatThrownBy(() -> PipelineFile.parse(text)).isInstanceOf(PipelineFile.InvalidFile.class).hasMessageContaining(message);
  }
}
