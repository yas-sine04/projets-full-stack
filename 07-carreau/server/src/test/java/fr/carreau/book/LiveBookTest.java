package fr.carreau.book;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import fr.carreau.ApiException;
import fr.carreau.book.Operation.Edit;
import fr.carreau.engine.Ref;
import fr.carreau.engine.Structure;
import fr.carreau.engine.Structure.Axis;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class LiveBookTest {
  private static LiveBook book() {
    return new LiveBook(0, Map.of(), new TreeMap<>());
  }

  private static Operation write(long base, int row, int col, String input) {
    return new Operation(UUID.randomUUID(), base, null, List.of(new Edit(new Ref(row, col), input, null)));
  }

  private static Operation rows(long base, boolean insert, int index, int count) {
    return new Operation(UUID.randomUUID(), base, new Structure(Axis.ROW, insert, index, count), List.of());
  }

  private static Operation undo(LiveBook book, LiveBook.Applied applied) {
    return new Operation(UUID.randomUUID(), book.version(), applied.undo().structure(), applied.undo().edits());
  }

  @Test
  void uneEcritureEnRetardSuitSaLigne() {
    var book = book();
    book.apply(write(0, 5, 0, "avant"));
    book.apply(rows(1, true, 2, 3));
    // Préparée sur la version 1 : la ligne 6 est devenue la 9, et la formule vise toujours la même cellule.
    book.apply(write(1, 5, 1, "=A6"));
    assertThat(book.sheet().inputs()).containsExactlyInAnyOrderEntriesOf(Map.of(new Ref(8, 0), "avant", new Ref(8, 1), "=A9"));
    assertThat(book.sheet().view(new Ref(8, 1)).text()).isEqualTo("avant");
    book.apply(rows(3, false, 8, 1));
    book.apply(write(3, 8, 2, "trop tard"));
    assertThat(book.sheet().inputs()).isEmpty();
  }

  @Test
  void adapteLesSuppressionsConcurrentes() {
    // Suppression des lignes 5 à 9 (index 4, 5 lignes) après une autre action.
    var delete = new Structure(Axis.ROW, false, 4, 5);
    record Case(Structure earlier, Structure expected) {}
    for (var c : List.of(
        new Case(new Structure(Axis.ROW, true, 0, 2), new Structure(Axis.ROW, false, 6, 5)),
        new Case(new Structure(Axis.ROW, true, 4, 2), new Structure(Axis.ROW, false, 6, 5)),
        new Case(new Structure(Axis.ROW, true, 9, 2), delete),
        new Case(new Structure(Axis.COL, true, 0, 2), delete),
        new Case(new Structure(Axis.ROW, false, 0, 2), new Structure(Axis.ROW, false, 2, 5)),
        new Case(new Structure(Axis.ROW, false, 2, 4), new Structure(Axis.ROW, false, 2, 3)),
        new Case(new Structure(Axis.ROW, false, 6, 1), new Structure(Axis.ROW, false, 4, 4)),
        new Case(new Structure(Axis.ROW, false, 7, 9), new Structure(Axis.ROW, false, 4, 3)),
        new Case(new Structure(Axis.ROW, false, 20, 1), delete))) {
      assertThat(LiveBook.adapt(delete, c.earlier())).as(c.earlier().toString()).isEqualTo(c.expected());
    }
    assertThat(LiveBook.adapt(delete, new Structure(Axis.ROW, false, 3, 9))).isNull();
    assertThatThrownBy(() -> LiveBook.adapt(delete, new Structure(Axis.ROW, true, 6, 1))).isInstanceOf(ApiException.class);
  }

  /** Vérification par force brute : quel que soit l'ordre, exactement les lignes choisies par chacun disparaissent. */
  @Test
  void deuxSuppressionsSimultaneesRetirentExactementLesLignesVoulues() {
    int size = 9;
    for (int i = 0; i < size; i++) for (int n = 1; i + n <= size; n++) for (int j = 0; j < size; j++) for (int m = 1; j + m <= size; m++) {
      var book = book();
      var edits = new ArrayList<Edit>();
      for (int r = 0; r < size; r++) edits.add(new Edit(new Ref(r, 0), "l" + r, null));
      book.apply(new Operation(UUID.randomUUID(), 0, null, edits));
      book.apply(rows(1, false, i, n));
      book.apply(rows(1, false, j, m));
      var expected = new ArrayList<String>();
      for (int r = 0; r < size; r++) if (!(r >= i && r < i + n) && !(r >= j && r < j + m)) expected.add("l" + r);
      assertThat(book.sheet().inputs().values()).as("%d+%d, %d+%d", i, n, j, m).containsExactlyElementsOf(expected);
      for (int r = 0; r < expected.size(); r++) assertThat(book.sheet().input(new Ref(r, 0))).isEqualTo(expected.get(r));
    }
  }

  @Test
  void annulerRespecteLeTravailDesAutres() {
    var book = book();
    var mine = book.apply(new Operation(UUID.randomUUID(), 0, null, List.of(new Edit(new Ref(0, 0), "a", null), new Edit(new Ref(1, 0), "b", null))));
    book.apply(write(1, 0, 0, "autre"));
    book.apply(undo(book, mine));
    assertThat(book.sheet().inputs()).isEqualTo(Map.of(new Ref(0, 0), "autre"));
  }

  @Test
  void annulerUneSuppressionRetablitAussiLesFormules() {
    var book = book();
    book.apply(write(0, 2, 0, "7"));
    book.apply(write(1, 5, 1, "=A3*2"));
    book.apply(write(2, 6, 1, "=SOMME(A1:A3)"));
    var before = book.sheet().inputs();
    var deleted = book.apply(rows(3, false, 2, 1));
    assertThat(book.sheet().view(new Ref(4, 1)).text()).isEqualTo("#REF!");
    var undone = book.apply(undo(book, deleted));
    assertThat(book.sheet().inputs()).isEqualTo(before);
    assertThat(book.sheet().view(new Ref(5, 1)).text()).isEqualTo("14");
    book.apply(undo(book, undone));
    assertThat(book.sheet().inputs()).hasSize(2);
  }

  @Test
  void refuseUneAnnulationDevenueImpossible() {
    var book = book();
    book.apply(write(0, 2, 0, "7"));
    var deleted = book.apply(rows(1, false, 2, 1));
    var late = undo(book, deleted);
    book.apply(rows(2, true, 0, 1));
    assertThatThrownBy(() -> book.apply(late)).isInstanceOf(ApiException.class).hasMessageContaining("Annulation impossible");
    assertThatThrownBy(() -> book.apply(write(99, 0, 0, "x"))).isInstanceOf(ApiException.class);
  }

  /**
   * Des actions aléatoires, puis tout annuler, puis tout rétablir. À chaque pas, un navigateur qui n'applique que les
   * différences reçues doit afficher exactement la feuille du serveur.
   */
  @Test
  void annulerToutPuisToutRetablir() {
    for (int seed = 0; seed < 300; seed++) {
      var random = new SplittableRandom(seed);
      var book = book();
      var screen = new HashMap<Ref, String>();
      var states = new ArrayDeque<Map<Ref, String>>();
      var undos = new ArrayDeque<LiveBook.Applied>();
      for (int step = 0; step < 15; step++) {
        states.push(book.sheet().inputs());
        Operation operation;
        if (random.nextInt(3) == 0) {
          boolean insert = random.nextBoolean();
          operation = new Operation(UUID.randomUUID(), book.version(), new Structure(random.nextBoolean() ? Axis.ROW : Axis.COL, insert, random.nextInt(5), random.nextInt(1, 3)), List.of());
        } else {
          var a = new Ref(random.nextInt(6), random.nextInt(6));
          var b = new Ref(random.nextInt(6), random.nextInt(6));
          var input = new String[] {"", "5", "=" + a + "+1", "=SOMME(" + a + ":" + b + ")"}[random.nextInt(4)];
          operation = write(book.version(), random.nextInt(6), random.nextInt(6), input);
        }
        undos.push(applyAndMirror(book, operation, screen, seed));
      }
      var end = book.sheet().inputs();
      var redos = new ArrayDeque<LiveBook.Applied>();
      while (!undos.isEmpty()) {
        redos.push(applyAndMirror(book, undo(book, undos.pop()), screen, seed));
        assertThat(book.sheet().inputs()).as("graine %d", seed).isEqualTo(states.pop());
      }
      while (!redos.isEmpty()) applyAndMirror(book, undo(book, redos.pop()), screen, seed);
      assertThat(book.sheet().inputs()).as("graine %d", seed).isEqualTo(end);
    }
  }

  private static LiveBook.Applied applyAndMirror(LiveBook book, Operation operation, Map<Ref, String> screen, int seed) {
    var applied = book.apply(operation);
    if (applied.structure() != null) {
      var moved = new HashMap<Ref, String>();
      screen.forEach((ref, text) -> {
        var to = applied.structure().move(ref);
        if (to != null) moved.put(to, text);
      });
      screen.clear();
      screen.putAll(moved);
    }
    for (var ref : applied.changed()) {
      var view = book.sheet().view(ref);
      if (view.input().isEmpty()) screen.remove(ref);
      else screen.put(ref, view.input() + "→" + view.text());
    }
    var expected = new HashMap<Ref, String>();
    book.sheet().inputs().keySet().forEach(ref -> expected.put(ref, book.sheet().view(ref).input() + "→" + book.sheet().view(ref).text()));
    assertThat(screen).as("graine %d, %s", seed, operation).isEqualTo(expected);
    return applied;
  }
}
