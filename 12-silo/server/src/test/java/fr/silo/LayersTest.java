package fr.silo;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

/** Le cœur range des octets : il ignore HTTP, S3 et la console, pour rester essayable sans eux. */
class LayersTest {
  @Test
  void theCoreKnowsNothingOfTheOutside() throws Exception {
    try (var files = Files.walk(Path.of("src/main/java/fr/silo/core"))) {
      for (Path f : files.filter(Files::isRegularFile).toList()) {
        assertThat(Files.readString(f)).as(f.toString()).doesNotContain("import fr.silo.s3", "import fr.silo.console", "import org.eclipse.jetty");
      }
    }
  }
}
