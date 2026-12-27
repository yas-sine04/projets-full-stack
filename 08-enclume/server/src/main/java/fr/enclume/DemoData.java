package fr.enclume;

import fr.enclume.account.Account;
import fr.enclume.account.Accounts;
import fr.enclume.account.Viewer;
import fr.enclume.git.GitStore;
import fr.enclume.git.Refs;
import fr.enclume.git.Writer;
import fr.enclume.repo.Repo;
import fr.enclume.repo.Repositories;
import fr.enclume.repo.Role;
import fr.enclume.ticket.PullSync;
import fr.enclume.ticket.Pulls;
import fr.enclume.ticket.Tickets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.PersonIdent;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.stereotype.Component;

/** Deux comptes et un petit projet en cours, créés une seule fois si DEMO_DATA=true. */
@Component
@ConditionalOnBooleanProperty("enclume.demo-data")
class DemoData implements ApplicationRunner {
  private static final String PASSWORD = "demo-enclume-2026";
  private static final String README = """
      # Marées

      Calcule la hauteur d'eau entre une basse et une pleine mer, par la **règle des douzièmes**.

      ```python
      from marees import hauteur

      hauteur(basse=1.2, pleine=7.2, heure=3)  # 4.2
      ```

      | Heure | Part de la montée |
      |---|---|
      | 1re et 6e | 1/12 |
      | 2e et 5e | 2/12 |
      | 3e et 4e | 3/12 |

      Lancer les tests : `python3 -m unittest`.
      """;
  private static final String CODE = """
      \"""Hauteur d'eau par la règle des douzièmes.\"""

      DOUZIEMES = [1, 2, 3, 3, 2, 1]


      def hauteur(basse, pleine, heure):
          \"""Hauteur d'eau après un nombre entier d'heures de marée montante.\"""
          montee = sum(DOUZIEMES[:heure]) / 12
          return basse + (pleine - basse) * montee
      """;
  private static final String BETTER = """
      \"""Hauteur d'eau par la règle des douzièmes.\"""

      DOUZIEMES = [1, 2, 3, 3, 2, 1]


      def hauteur(basse, pleine, heure):
          \"""Hauteur d'eau après un nombre d'heures de marée montante, de 0 à 6.\"""
          if not 0 <= heure <= 6:
              raise ValueError("L'heure doit être comprise entre 0 et 6.")
          entieres = int(heure)
          montee = sum(DOUZIEMES[:entieres])
          if entieres < 6:
              montee += DOUZIEMES[entieres] * (heure - entieres)
          return basse + (pleine - basse) * montee / 12
      """;
  private static final String TESTS = """
      import unittest

      from marees import hauteur


      class Hauteur(unittest.TestCase):
          def test_mi_maree(self):
              self.assertAlmostEqual(hauteur(1.2, 7.2, 3), 4.2)

          def test_pleine_mer(self):
              self.assertAlmostEqual(hauteur(1.2, 7.2, 6), 7.2)
      """;
  private static final String MORE_TESTS = TESTS + """

          def test_demi_heure(self):
              self.assertAlmostEqual(hauteur(0, 12, 2.5), 4.5)

          def test_hors_limites(self):
              with self.assertRaises(ValueError):
                  hauteur(0, 12, -1)
      """;
  private static final String PIPELINE = """
      image: python:3.13-alpine
      jobs:
        syntaxe:
          script: python3 -m py_compile marees.py test_marees.py
        tests:
          needs: syntaxe
          script: python3 -m unittest -v
        exemple:
          needs: syntaxe
          script:
            - echo "Hauteur à mi-marée"
            - python3 -c "from marees import hauteur; print(hauteur(1.2, 7.2, 3))"
      """;

  private final Accounts accounts;
  private final Repositories repositories;
  private final GitStore git;
  private final Tickets tickets;
  private final Pulls pulls;
  private final PullSync sync;

  DemoData(Accounts accounts, Repositories repositories, GitStore git, Tickets tickets, Pulls pulls, PullSync sync) {
    this.accounts = accounts;
    this.repositories = repositories;
    this.git = git;
    this.tickets = tickets;
    this.pulls = pulls;
    this.sync = sync;
  }

  @Override
  public void run(ApplicationArguments arguments) {
    Account camille;
    try {
      camille = accounts.register("demo", "demo@demo.test", "Camille", PASSWORD);
    } catch (ApiException e) {
      return; // déjà créés
    }
    var alex = accounts.register("alex", "alex@demo.test", "Alex", PASSWORD);
    var repo = repositories.create(camille, "marees", "Hauteur d'eau par la règle des douzièmes", false);
    repositories.setMember(repo, "alex", Role.WRITE);

    var first = commit(repo, "main", null, camille, 9, "Calcule la hauteur aux heures entières", Map.of("marees.py", CODE, "LISEZMOI.md", README));
    var second = commit(repo, "main", first, alex, 6, "Teste la mi-marée et la pleine mer", Map.of("test_marees.py", TESTS));
    var main = commit(repo, "main", second, camille, 3, "Lance les tests à chaque envoi", Map.of(".enclume.yml", PIPELINE));
    sync.sync(repo.id(), camille);
    var change = commit(repo, "demi-heures", main, alex, 1, "Accepte les heures décimales", Map.of("marees.py", BETTER, "test_marees.py", MORE_TESTS));
    sync.sync(repo.id(), alex);

    tickets.addLabel(repo, "bogue", 1);
    tickets.addLabel(repo, "idée", 5);
    var labels = tickets.labels(repo);
    var asCamille = new Viewer(camille, false, true);
    var asAlex = new Viewer(alex, false, true);
    int bug = tickets.create(repo, asCamille, "Une heure négative donne un résultat faux", "`hauteur(0, 12, -1)` renvoie `11.0` au lieu d'une erreur. Confirmé sur `main`.");
    int idea = tickets.create(repo, asAlex, "Calculer aussi la marée descendante", "La règle est la même, à l'envers. @demo, une fonction à part ou un paramètre ?");
    tickets.setLabels(repo, bug, labels.stream().filter(l -> l.name().equals("bogue")).map(Tickets.Label::id).toList());
    tickets.setLabels(repo, idea, labels.stream().filter(l -> l.name().equals("idée")).map(Tickets.Label::id).toList());
    tickets.setAssignees(repo, asCamille, bug, List.of("alex"));
    int pull = pulls.create(repo, asAlex, "demi-heures", "main", "Accepte les heures décimales", "Entre deux heures pleines, la montée est supposée régulière.\n\nCorrige #" + bug);
    pulls.openThread(repo, asCamille, pull, "marees.py", false, 8, change.name(), "Et pour la marée descendante du #" + idea + " ? On pourrait accepter de 6 à 12.");
    repositories.protect(repo, "main", 1, true);
  }

  private ObjectId commit(Repo repo, String branch, ObjectId parent, Account author, int daysAgo, String message, Map<String, String> files) {
    return git.with(repo.id(), r -> {
      var who = new PersonIdent(Pulls.ident(author), Instant.now().minus(Duration.ofDays(daysAgo)), ZoneId.systemDefault());
      ObjectId last = parent;
      ObjectId tree = null;
      for (var file : files.entrySet()) {
        tree = Writer.treeWith(r, last == null ? null : Refs.commit(r, last).orElseThrow(), file.getKey(), file.getValue()).orElseThrow();
        // Commit intermédiaire, que rien ne désigne : il ne sert qu'à enchaîner les fichiers.
        last = Writer.commit(r, tree, List.of(), who, message);
      }
      var id = Writer.commit(r, tree, parent == null ? List.of() : List.of(parent), who, message);
      var before = Refs.branch(r, branch).orElse(null);
      Refs.move(r, "refs/heads/" + branch, before == null ? ObjectId.zeroId() : before, id, who, "exemple");
      return id;
    });
  }
}
