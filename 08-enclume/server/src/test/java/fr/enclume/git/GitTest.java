package fr.enclume.git;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import org.eclipse.jgit.diff.HistogramDiff;
import org.eclipse.jgit.diff.RawText;
import org.eclipse.jgit.diff.RawTextComparator;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitTest {
  private static final PersonIdent ANNA = new PersonIdent("Anna", "anna@exemple.test");
  @TempDir Path folder;
  private Repository r;

  @BeforeEach
  void create() throws IOException {
    var store = new GitStore(folder);
    store.create(1, "main");
    r = store.open(1);
  }

  @AfterEach
  void close() {
    r.close();
  }

  private RevCommit write(RevCommit parent, String path, String text) throws IOException {
    var tree = Writer.treeWith(r, parent, path, text).orElseThrow();
    return Refs.commit(r, Writer.commit(r, tree, parent == null ? List.of() : List.of(parent), ANNA, "Écrit " + path + "\n\nCorps")).orElseThrow();
  }

  @Test
  void litDossiersFichiersEtHistorique() throws IOException {
    var one = write(null, "LISEZMOI.md", "Bonjour");
    var two = write(one, "src/App.java", "class App {}\n");
    var three = write(two, "LISEZMOI.md", "Bonsoir");
    assertThat(Browser.directory(r, three, "").orElseThrow()).extracting(Browser.Entry::name, Browser.Entry::type)
        .containsExactly(org.assertj.core.groups.Tuple.tuple("src", Browser.Type.DIRECTORY), org.assertj.core.groups.Tuple.tuple("LISEZMOI.md", Browser.Type.FILE));
    assertThat(Browser.directory(r, three, "src/App.java")).isEmpty();
    assertThat(Browser.file(r, three, "src/App.java").orElseThrow().text()).isEqualTo("class App {}\n");
    assertThat(Browser.file(r, three, "src")).isEmpty();
    assertThat(Browser.history(r, three, "LISEZMOI.md", 0, 10)).extracting(CommitInfo::sha).containsExactly(three.name(), one.name());
    assertThat(Browser.history(r, three, "", 1, 1)).extracting(CommitInfo::title).containsExactly("Écrit src/App.java");
    assertThat(Browser.search(r, three, "CLASS", 1000).hits()).containsExactly(new Browser.Hit("src/App.java", 1, "class App {}"));
  }

  @Test
  void refuseCheminsDangereuxOuIncompatibles() throws IOException {
    var one = write(null, "a/b", "x");
    assertThat(List.of("../x", ".git/config", "a//b", "/abs", "a/../b", "", "con", "a/.GIT/x")).noneMatch(Writer::validPath);
    assertThat(List.of("a", "a/b c.txt", ".github/été.yml")).allMatch(Writer::validPath);
    assertThat(Writer.treeWith(r, one, "a", "x")).isEmpty();
    assertThat(Writer.treeWith(r, one, "a/b/c", "x")).isEmpty();
  }

  @Test
  void neResoutQueDesNomsSimples() throws IOException {
    var one = write(null, "a", "1");
    var two = write(one, "a", "2");
    assertThat(Refs.move(r, "refs/heads/main", null, two, ANNA, "test")).isTrue();
    assertThat(Refs.move(r, "refs/heads/main", one, one, ANNA, "test")).as("la branche a changé").isFalse();
    assertThat(Refs.resolve(r, "main")).contains(two);
    assertThat(Refs.resolve(r, one.name().substring(0, 8))).contains(one);
    for (var name : List.of("main~1", "HEAD^", ":/Écrit", "main@{0}", "../main", "0".repeat(40), "-x", "")) assertThat(Refs.resolve(r, name)).as(name).isEmpty();
  }

  @Test
  void fusionneOuNommeLesConflits() throws IOException {
    var base = write(null, "f", "a\nb\nc\nd\ne\n");
    var ours = write(base, "f", "A\nb\nc\nd\ne\n");
    var clean = Writer.merge(r, ours, write(base, "f", "a\nb\nc\nd\nE\n"));
    var merged = Refs.commit(r, Writer.commit(r, clean.tree(), List.of(ours), ANNA, "Fusion")).orElseThrow();
    assertThat(Browser.file(r, merged, "f").orElseThrow().text()).isEqualTo("A\nb\nc\nd\nE\n");
    assertThat(Writer.merge(r, ours, write(base, "f", "autre\nb\nc\nd\ne\n")).conflicts()).containsExactly("f");
  }

  @Test
  void decoupeLesDifferencesEnBlocs() throws IOException {
    var text = new StringBuilder();
    for (int i = 1; i <= 30; i++) text.append("ligne ").append(i).append('\n');
    var one = write(null, "f", text.toString());
    var two = write(one, "f", text.toString().replace("ligne 2\n", "deux\n").replace("ligne 25\n", ""));
    var file = Diffs.between(r, one, two).files().getFirst();
    assertThat(file.hunks()).hasSize(2);
    assertThat(file.hunks().get(0).lines()).startsWith(new Diffs.Line(1, 1, "ligne 1"), new Diffs.Line(2, 0, "ligne 2"), new Diffs.Line(0, 2, "deux"), new Diffs.Line(3, 3, "ligne 3")).hasSize(6);
    assertThat(file.hunks().get(1).lines()).contains(new Diffs.Line(25, 0, "ligne 25"), new Diffs.Line(26, 25, "ligne 26"));
    assertThat(Diffs.between(r, null, one).added()).isEqualTo(30);
    assertThat(Diffs.excerpt(r, two, "f", 2)).contains("ligne 1\ndeux");
    assertThat(Diffs.excerpt(r, two, "f", 99)).isEmpty();
  }

  /** Suivre une ligne doit donner la même ligne, et ne la perdre que si elle a vraiment été touchée. */
  @Test
  void suitUneLigneAuFilDesVersions() {
    var random = new Random(8);
    for (int round = 0; round < 500; round++) {
      var before = new ArrayList<String>();
      for (int i = 0; i < 20; i++) before.add("unique " + round + " " + i);
      var after = new ArrayList<>(before);
      for (int i = 0; i < 6; i++) {
        int at = random.nextInt(after.size());
        if (random.nextBoolean()) after.add(at, "ajout " + i);
        else after.remove(at);
      }
      var edits = new HistogramDiff().diff(RawTextComparator.DEFAULT, raw(before), raw(after));
      for (int line = 1; line <= before.size(); line++) {
        int expected = after.indexOf(before.get(line - 1)) + 1;
        assertThat(Diffs.follow(edits, line)).isEqualTo(expected == 0 ? Optional.empty() : Optional.of(expected));
      }
    }
  }

  private static RawText raw(List<String> lines) {
    return new RawText((String.join("\n", lines) + "\n").getBytes());
  }

  @Test
  void attribueChaqueLigneEtArchive() throws IOException {
    var one = write(null, "f", "a\nb\n");
    var two = write(one, "f", "a\nB\n");
    var blame = Browser.blame(r, two, "f").orElseThrow();
    assertThat(blame.lines().stream().map(i -> blame.commits().get(i).sha())).containsExactly(one.name(), two.name());
    var out = new ByteArrayOutputStream();
    Archives.tar(r, two, out);
    assertThat(out.toString()).contains("a\nB\n");
  }
}
