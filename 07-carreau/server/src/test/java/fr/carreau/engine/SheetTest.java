package fr.carreau.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import fr.carreau.engine.Structure.Axis;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.SplittableRandom;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class SheetTest {
  private static Ref ref(String name) {
    return RefText.parse(name).orElseThrow().ref();
  }

  private static String text(Sheet sheet, String name) {
    return sheet.view(ref(name)).text();
  }

  @Test
  void neRecalculeQueCeQuiDepend() {
    var sheet = new Sheet(FormulaTest.data("A1", "1", "A2", "=A1+1", "A3", "=A2*2", "B1", "=5+5", "B2", "=SOMME(A1:A3)"));
    assertThat(sheet.set(Map.of(ref("A1"), "2"))).containsExactlyInAnyOrder(ref("A1"), ref("A2"), ref("A3"), ref("B2"));
    assertThat(text(sheet, "B2")).isEqualTo("11");
    // La valeur de A2 ne change pas : rien d'autre à signaler.
    assertThat(sheet.set(Map.of(ref("A2"), "=3"))).containsExactly(ref("A2"));
    assertThat(sheet.set(Map.of(ref("A2"), "=3"))).isEmpty();
  }

  @Test
  void signaleLesCyclesPuisSEnRemet() {
    var sheet = new Sheet(FormulaTest.data("A1", "=B1", "B1", "=C1", "C1", "=A1", "D1", "=A1+1", "E1", "=SIERREUR(A1;\"boucle\")", "F1", "=F1", "G1", "=SOMME(G1:G9)"));
    for (var cell : new String[] {"A1", "B1", "C1", "D1", "F1", "G1"}) assertThat(text(sheet, cell)).as(cell).isEqualTo("#CYCLE!");
    assertThat(text(sheet, "E1")).isEqualTo("boucle");
    sheet.set(Map.of(ref("C1"), "7"));
    assertThat(text(sheet, "D1")).isEqualTo("8");
    assertThat(text(sheet, "E1")).isEqualTo("7");
  }

  @Test
  void supporteUneTresLongueChaine() {
    var inputs = new HashMap<Ref, String>();
    // Serpente à travers toute la feuille : 104 000 cellules qui dépendent chacune de la précédente.
    for (int i = 1; i < Ref.ROWS * Ref.COLS; i++) inputs.put(new Ref(i / Ref.COLS, i % Ref.COLS), "=" + new Ref((i - 1) / Ref.COLS, (i - 1) % Ref.COLS) + "+1");
    inputs.put(new Ref(0, 0), "1");
    var sheet = new Sheet(inputs);
    var last = new Ref(Ref.ROWS - 1, Ref.COLS - 1);
    assertThat(sheet.view(last).text()).isEqualTo("104000");
    sheet.set(Map.of(new Ref(0, 0), "=" + last));
    assertThat(sheet.view(new Ref(1000, 10)).text()).isEqualTo("#CYCLE!");
  }

  @Test
  void refuseUneFeuilleTropLourdeSansRienChanger() {
    var sheet = new Sheet(FormulaTest.data("A1", "1"));
    var heavy = new HashMap<Ref, String>();
    for (int i = 0; i < 200; i++) heavy.put(new Ref(i, 51), "=SOMME(A1:AY2000)");
    assertThatThrownBy(() -> sheet.set(heavy)).isInstanceOf(TooHeavyException.class);
    assertThat(sheet.inputs()).hasSize(1);
    assertThat(sheet.set(FormulaTest.data("B1", "=SOMME(A1:A2000)"))).hasSize(1);
    // Un texte qui double à chaque ligne s'arrête à la limite au lieu de remplir la mémoire.
    var doubling = new HashMap<Ref, String>();
    doubling.put(new Ref(0, 5), "abcdefgh");
    for (int i = 1; i < 100; i++) doubling.put(new Ref(i, 5), "=F" + i + "&F" + i);
    sheet.set(doubling);
    assertThat(sheet.view(new Ref(99, 5)).text()).isEqualTo("#VALEUR!");
  }

  @Test
  void adapteLesFormulesSansToucherAuReste() {
    var insertRow3 = new Structure(Axis.ROW, true, 2, 2);
    assertThat(Rewriter.follow("= somme( A1:a5 ) + $B$3*c2 & \"A9\"", insertRow3)).isEqualTo("= somme( A1:A7 ) + $B$5*c2 & \"A9\"");
    var deleteRows2To4 = new Structure(Axis.ROW, false, 1, 3);
    assertThat(Rewriter.follow("=SOMME(A1:A5)+A3+A5+SOMME(B2:B4)+SOMME(C3:C9)", deleteRows2To4)).isEqualTo("=SOMME(A1:A2)+#REF!+A2+SOMME(#REF!)+SOMME(C2:C6)");
    assertThat(Rewriter.follow("=D1:$B2", new Structure(Axis.COL, true, 2, 1))).isEqualTo("=E1:$B2");
    assertThat(Rewriter.follow("A5", insertRow3)).isEqualTo("A5");
    assertThat(Rewriter.follow("=A5+(", insertRow3)).isEqualTo("=A7+(");
    assertThat(Rewriter.follow("=A5+~", insertRow3)).isEqualTo("=A5+~");
    assertThat(Rewriter.shift("=A1+$A1+A$1+$A$1+SOMME(B1:C$2)", 2, 1)).isEqualTo("=B3+$A3+B$1+$A$1+SOMME(C3:D$2)");
    assertThat(Rewriter.shift("=A1", -1, 0)).isEqualTo("=#REF!");
  }

  @Test
  void refuseDeFaireSortirDesCellules() {
    var sheet = new Sheet(Map.of(new Ref(Ref.ROWS - 1, 0), "x"));
    assertThatThrownBy(() -> sheet.restructured(new Structure(Axis.ROW, true, 0, 1))).isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> new Structure(Axis.COL, false, 50, 3)).isInstanceOf(IllegalArgumentException.class);
  }

  // Comparaisons sur des feuilles aléatoires

  private static final int SIDE = 6;

  private static String randomInput(SplittableRandom random) {
    var a = new Ref(random.nextInt(SIDE), random.nextInt(SIDE));
    var b = new Ref(random.nextInt(SIDE), random.nextInt(SIDE));
    return switch (random.nextInt(10)) {
      case 0 -> "";
      case 1, 2, 3 -> Integer.toString(random.nextInt(20));
      case 4 -> "mot";
      case 5 -> "=" + a + "+" + b;
      case 6 -> "=SOMME(" + a + ":" + b + ")";
      case 7 -> "=SI(" + a + ">5;" + b + ";-1)";
      case 8 -> "=SIERREUR(" + a + "*2;0)";
      default -> "=" + a + "&\"-\"";
    };
  }

  private static Map<Ref, String> randomChanges(SplittableRandom random) {
    var changes = new HashMap<Ref, String>();
    for (int n = random.nextInt(1, 6); n > 0; n--) changes.put(new Ref(random.nextInt(SIDE), random.nextInt(SIDE)), randomInput(random));
    return changes;
  }

  private static Map<Ref, Sheet.View> views(Sheet sheet) {
    var views = new HashMap<Ref, Sheet.View>();
    for (int r = 0; r < SIDE * 2; r++) for (int c = 0; c < SIDE * 2; c++) views.put(new Ref(r, c), sheet.view(new Ref(r, c)));
    return views;
  }

  /** Le recalcul partiel doit donner exactement la même feuille qu'un calcul complet, et n'oublier aucun changement. */
  @Test
  void leRecalculPartielEquivautAuCalculComplet() {
    int cycles = 0;
    for (int seed = 0; seed < 400; seed++) {
      var random = new SplittableRandom(seed);
      var sheet = new Sheet();
      for (int step = 0; step < 25; step++) {
        var before = views(sheet);
        var changed = sheet.set(randomChanges(random));
        var after = views(sheet);
        Set<Ref> expected = new HashSet<>();
        after.forEach((ref, view) -> { if (!view.equals(before.get(ref))) expected.add(ref); });
        assertThat(changed).as("graine %d, étape %d", seed, step).isEqualTo(expected);
        assertThat(after).as("graine %d, étape %d", seed, step).isEqualTo(views(new Sheet(sheet.inputs())));
        if (after.values().stream().anyMatch(v -> v.text().equals("#CYCLE!"))) cycles++;
      }
    }
    assertThat(cycles).isGreaterThan(100); // l'essai a bien rencontré des cycles
  }

  /** Insérer ne change aucune valeur ; supprimer ce qu'on vient d'insérer rend la feuille d'origine, au caractère près. */
  @Test
  void insererDeplaceSansChangerLesValeurs() {
    for (int seed = 0; seed < 400; seed++) {
      var random = new SplittableRandom(seed);
      var sheet = new Sheet();
      for (int i = 0; i < 8; i++) sheet.set(randomChanges(random));
      var insert = new Structure(random.nextBoolean() ? Axis.ROW : Axis.COL, true, random.nextInt(SIDE + 1), random.nextInt(1, 4));
      var moved = new Sheet(sheet.restructured(insert));
      for (var ref : sheet.inputs().keySet()) {
        assertThat(moved.value(insert.move(ref))).as("graine %d, %s, %s", seed, insert, ref).isEqualTo(sheet.value(ref));
      }
      assertThat(moved.restructured(insert.inverse())).as("graine %d", seed).isEqualTo(sheet.inputs());
    }
  }

  @Test
  void nommeLesColonnes() {
    assertThat(IntStream.of(0, 25, 26, 51).mapToObj(Ref::columnName)).containsExactly("A", "Z", "AA", "AZ");
    assertThat(new Ref(9, 27)).hasToString("AB10");
  }
}
