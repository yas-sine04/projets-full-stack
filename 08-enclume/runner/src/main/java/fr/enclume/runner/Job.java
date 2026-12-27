package fr.enclume.runner;

import java.util.Map;

record Job(long id, String claim, String repository, String name, String ref, String sha, String image, String script, int timeoutMinutes) {
  /** S'arrête à la première commande qui échoue et affiche chaque commande. */
  String shell() {
    return "set -ex\n" + script;
  }

  Map<String, String> variables() {
    return Map.of("CI", "true", "ENCLUME_REPO", repository, "ENCLUME_JOB", name, "ENCLUME_REF", ref, "ENCLUME_SHA", sha);
  }
}
