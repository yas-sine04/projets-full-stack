package fr.enclume.ci;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.MarkedYAMLException;
import org.yaml.snakeyaml.error.YAMLException;

/** Lit et vérifie .enclume.yml. Toute erreur nomme ce qui ne va pas. */
final class PipelineFile {
  static final String NAME = ".enclume.yml";
  private static final int MAX_JOBS = 50;

  record Step(String name, String image, String script, List<String> needs, int timeoutMinutes) {}

  static final class InvalidFile extends Exception {
    InvalidFile(String message) {
      super(message);
    }
  }

  private PipelineFile() {}

  static List<Step> parse(String text) throws InvalidFile {
    var options = new LoaderOptions();
    options.setAllowDuplicateKeys(false);
    options.setMaxAliasesForCollections(10);
    options.setCodePointLimit(100_000);
    Object root;
    try {
      root = new Yaml(new SafeConstructor(options)).load(text);
    } catch (MarkedYAMLException e) {
      throw new InvalidFile("YAML illisible" + (e.getProblemMark() == null ? "." : " à la ligne " + (e.getProblemMark().getLine() + 1) + "."));
    } catch (YAMLException e) {
      throw new InvalidFile("YAML illisible ou trop gros.");
    }
    var file = map(root, "Le fichier");
    known(file, Set.of("image", "jobs"), "Le fichier");
    var defaultImage = file.get("image") == null ? null : image(file.get("image"), "Le fichier");
    var jobs = map(file.get("jobs"), "« jobs »");
    if (jobs.isEmpty() || jobs.size() > MAX_JOBS) throw new InvalidFile("Déclarez entre 1 et " + MAX_JOBS + " travaux dans « jobs ».");
    var steps = new LinkedHashMap<String, Step>();
    for (var job : jobs.entrySet()) {
      var name = job.getKey();
      if (!name.matches("[\\p{L}\\p{N}_ -]{1,40}")) throw new InvalidFile("Nom de travail invalide : « " + name + " ».");
      var where = "Le travail « " + name + " »";
      var fields = map(job.getValue(), where);
      known(fields, Set.of("image", "script", "needs", "timeout"), where);
      var image = fields.get("image") == null ? defaultImage : image(fields.get("image"), where);
      if (image == null) throw new InvalidFile(where + " n'a pas d'image.");
      var script = texts(fields.get("script"), where + ", « script »,");
      if (script.isEmpty()) throw new InvalidFile(where + " n'a pas de « script ».");
      var timeout = fields.getOrDefault("timeout", 15);
      if (!(timeout instanceof Integer minutes) || minutes < 1 || minutes > 120) throw new InvalidFile(where + " : « timeout » se donne en minutes, de 1 à 120.");
      steps.put(name, new Step(name, image, String.join("\n", script), texts(fields.get("needs"), where + ", « needs »,"), minutes));
    }
    for (var step : steps.values()) {
      for (var need : step.needs()) if (!steps.containsKey(need)) throw new InvalidFile("Le travail « " + step.name() + " » attend « " + need + " », qui n'existe pas.");
    }
    checkCycles(steps);
    return List.copyOf(steps.values());
  }

  private static void checkCycles(Map<String, Step> steps) throws InvalidFile {
    var done = new HashSet<String>();
    boolean progress = true;
    while (progress) {
      progress = false;
      for (var step : steps.values()) if (!done.contains(step.name()) && done.containsAll(step.needs())) progress = done.add(step.name());
    }
    if (done.size() < steps.size()) {
      var stuck = steps.keySet().stream().filter(n -> !done.contains(n)).toList();
      throw new InvalidFile("Ces travaux s'attendent mutuellement : " + String.join(", ", stuck) + ".");
    }
  }

  private static Map<String, Object> map(Object value, String where) throws InvalidFile {
    if (!(value instanceof Map<?, ?> found)) throw new InvalidFile(where + " doit contenir des champs.");
    var result = new LinkedHashMap<String, Object>();
    found.forEach((k, v) -> result.put(String.valueOf(k), v));
    return result;
  }

  private static void known(Map<String, Object> fields, Set<String> allowed, String where) throws InvalidFile {
    for (var field : fields.keySet()) if (!allowed.contains(field)) throw new InvalidFile(where + " contient un champ inconnu : « " + field + " ».");
  }

  private static String image(Object value, String where) throws InvalidFile {
    // Ne commence jamais par un tiret : l'image ne peut pas devenir une option de la commande docker.
    if (!(value instanceof String name) || !name.matches("[a-z0-9][A-Za-z0-9._/:@-]{0,199}")) throw new InvalidFile(where + " : image invalide.");
    return name;
  }

  private static List<String> texts(Object value, String where) throws InvalidFile {
    if (value == null) return List.of();
    var result = new ArrayList<String>();
    for (var item : value instanceof List<?> list ? list : List.of(value)) {
      if (item instanceof Map || item instanceof List || item == null) throw new InvalidFile(where + " doit contenir des textes (mettez entre guillemets une commande qui contient « : »).");
      result.add(item.toString());
    }
    return result;
  }
}
