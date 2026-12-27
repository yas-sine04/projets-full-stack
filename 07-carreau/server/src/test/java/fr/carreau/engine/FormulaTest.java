package fr.carreau.engine;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class FormulaTest {
  /** Petite feuille commune : A nombres, B textes, C cas particuliers. */
  private static final Map<Ref, String> DATA = data(
      "A1", "10", "A2", "2,5", "A3", "1 000", "A4", "50 %", "B1", "Pomme", "B2", "poire", "B3", "Prune", "B4", "'12",
      "C1", "vrai", "C2", "=1/0", "C3", "texte");

  static Map<Ref, String> data(String... pairs) {
    var map = new LinkedHashMap<Ref, String>();
    for (int i = 0; i < pairs.length; i += 2) map.put(RefText.parse(pairs[i]).orElseThrow().ref(), pairs[i + 1]);
    return map;
  }

  static String text(String formula) {
    var sheet = new Sheet(DATA);
    var at = new Ref(20, 20);
    sheet.set(Map.of(at, formula));
    return sheet.view(at).text();
  }

  @ParameterizedTest
  @CsvSource(delimiter = '|', quoteCharacter = '\0', value = {
      "=1+2*3 | 7", "=(1+2)*3 | 9", "=2^3^2 | 64", "=-2^2 | 4", "=10-4-3 | 3", "=8/4/2 | 1", "=50%*10 | 5", "=1,5+,5 | 2",
      "=0,1+0,2 | 0,3", "=0,1+0,2=0,3 | VRAI", "=1/3 | 0,3333333333", "=1/3*3 | 1", "=2^0,5 | 1,4142135624", "=(-8)^3 | -512", "=2^-2 | 0,25",
      "=1&2 | 12", "=\"a\"\"b\" | a\"b", "=\"3\"+4 | 7", "=\"x\"+1 | #VALEUR!", "=1<2 | VRAI", "=\"a\"=\"A\" | VRAI", "=9<\"a\" | VRAI",
      "=A1 | 10", "=$A$1*a2 | 25", "=A3 | 1000", "=A4 | 0,5", "=Z99 | 0", "=Z99=\"\" | VRAI", "=Z99&\"x\" | x", "=A1:A3 | #VALEUR!",
      "=1/0 | #DIV/0!", "=C2+1 | #DIV/0!", "=10^400 | #NOMBRE!", "=10^10^10 | 1E100", "=9^999999999 | #NOMBRE!", "=10^200*10^200 | #NOMBRE!", "=0^0 | 1", "=(-1)^0,5 | #NOMBRE!",
      "=1+ | #SYNTAXE!", "=(1 | #SYNTAXE!", "=1 2 | #SYNTAXE!", "=SOMME(1,2) | 1,2", "=SOMME() | #SYNTAXE!", "=TRUC(1) | #NOM?", "=truc | #NOM?", "=A2001 | #NOM?", "=\"a | #SYNTAXE!",
      "=123456789012345678 | 1,23457E17", "=0,000000000001 | 1E-12"})
  void calculeLesOperateurs(String formula, String expected) {
    assertThat(text(formula)).as(formula).isEqualTo(expected);
  }

  @ParameterizedTest
  @CsvSource(delimiter = '|', quoteCharacter = '\0', value = {
      "=SOMME(A1:A4) | 1013", "=somme(A1:B4;1) | 1014", "=SOMME(A1:C4) | #DIV/0!", "=MOYENNE(A1:A2) | 6,25", "=MOYENNE(B1:B2) | #DIV/0!", "=MIN(A1:A4) | 0,5", "=MAX(A1:A4;5000) | 5000",
      "=NB(A1:B4) | 4", "=NBVAL(A1:B9) | 8", "=NB.SI(A1:A4;\">=10\") | 2", "=NB.SI(B1:B4;\"p*\") | 3", "=NB.SI(B1:B4;\"P??re\") | 1", "=NB.SI(B1:B4;\"<>pomme\") | 3", "=NB.SI(A1:A4;10) | 1", "=NB.SI(B1:B4;\"12\") | 0",
      "=SOMME.SI(B1:B3;\"pr*\";A1:A3) | 1000", "=SOMME.SI(A1:A4;\"<5\") | 3", "=SOMME.SI(B1:B3;\"p*\";A1:A2) | #VALEUR!", "=MOYENNE.SI(A1:A4;\">1000\") | #DIV/0!",
      "=SI(A1>5;\"grand\";1/0) | grand", "=SI(FAUX;1) | FAUX", "=SI(\"x\";1;2) | #VALEUR!", "=SIERREUR(C2;\"-\") | -", "=SIERREUR(5;0) | 5", "=ET(VRAI;1) | VRAI", "=OU(FAUX;0) | FAUX", "=NON(C1) | FAUX", "=ESTVIDE(Z1) | VRAI",
      "=ABS(-3) | 3", "=ARRONDI(2,345;2) | 2,35", "=ARRONDI(-2,5) | -3", "=ARRONDI(1234;-2) | 1200", "=ARRONDI.SUP(1,01;1) | 1,1", "=ARRONDI.INF(-1,99) | -1", "=ENT(-1,5) | -2", "=MOD(-1;3) | 2", "=MOD(5;0) | #DIV/0!", "=RACINE(2) | 1,4142135624", "=RACINE(-1) | #NOMBRE!",
      "=CONCAT(B1:B2;\"!\") | Pommepoire!", "=NBCAR(B1) | 5", "=MAJUSCULE(\"été\") | ÉTÉ", "=MINUSCULE(B1) | pomme", "=SUPPRESPACE(\"  a   b \") | a b", "=GAUCHE(B1;2) | Po", "=DROITE(B1;99) | Pomme", "=GAUCHE(B1;-1) | #VALEUR!",
      "=RECHERCHEV(2,5;A1:B4;2) | poire", "=RECHERCHEV(\"PRUNE\";B1:C4;1) | Prune", "=RECHERCHEV(77;A1:B4;2) | #N/A", "=RECHERCHEV(10;A1:B4;3) | #REF!"})
  void calculeLesFonctions(String formula, String expected) {
    assertThat(text(formula)).as(formula).isEqualTo(expected);
  }

  @Test
  void toutesLesFonctionsSontEssayees() throws Exception {
    var source = Files.readString(Path.of("src/test/java/fr/carreau/engine/FormulaTest.java")).toUpperCase();
    assertThat(Sheet.functions()).hasSize(30).allMatch(name -> source.contains("=" + name + "("));
  }

  @Test
  void lAideDeLInterfaceListeToutesLesFonctions() throws Exception {
    var help = Files.readString(Path.of("../web/src/functions.ts"));
    var listed = Pattern.compile("^ {2}\\[\"([^\"]+)\"", Pattern.MULTILINE).matcher(help).results().map(m -> m.group(1)).toList();
    assertThat(listed).containsExactlyInAnyOrderElementsOf(Sheet.functions());
  }

  @Test
  void interpreteLaSaisie() {
    var sheet = new Sheet(data("A1", "12,50", "A2", "5 %", "A3", "'007", "A4", "1 2", "A5", "=", "A6", "-1 234,5", "A7", "1.5", "A8", "e5", "A9", "+"));
    assertThat(sheet.view(new Ref(0, 0))).isEqualTo(new Sheet.View("12,50", "12,50", Sheet.Kind.NUMBER));
    assertThat(sheet.view(new Ref(2, 0))).isEqualTo(new Sheet.View("'007", "007", Sheet.Kind.TEXT));
    assertThat(List.of(1, 3, 4, 5, 6, 7, 8).stream().map(r -> sheet.view(new Ref(r, 0)).kind()))
        .containsExactly(Sheet.Kind.NUMBER, Sheet.Kind.TEXT, Sheet.Kind.TEXT, Sheet.Kind.NUMBER, Sheet.Kind.TEXT, Sheet.Kind.TEXT, Sheet.Kind.TEXT);
  }

  /** Quoi qu'on tape, l'analyse se termine par une valeur ou une erreur affichable, jamais par une exception. */
  @Test
  void neSeBrisePasSurUneSaisieQuelconque() {
    var parts = List.of("=", "(", ")", ";", ":", "\"", "A1", "$B$2", "ZZ1", "1", ",", "%", "-", "^", "&", "<", ">", "SOMME", "SI", "#REF!", "#", " ", "é", "$", "1E9", "NB.SI", "*", "\0", "😀");
    var random = new SplittableRandom(1);
    for (int i = 0; i < 30_000; i++) {
      var formula = new StringBuilder("=");
      for (int n = random.nextInt(1, 14); n > 0; n--) formula.append(parts.get(random.nextInt(parts.size())));
      text(formula.toString());
    }
    assertThat(text("=" + "(".repeat(1500) + "1" + ")".repeat(400))).isEqualTo("#SYNTAXE!");
    assertThat(text("=" + "-".repeat(1900) + "1")).isEqualTo("#SYNTAXE!");
    assertThat(text("=1" + "+1".repeat(900))).isEqualTo("901");
    assertThat(text("=\"" + "a".repeat(1900))).isEqualTo("#SYNTAXE!");
  }

  /** La place sur la pile dépend de la machine : on la réduit exprès. */
  @Test
  void uneTresLongueFormuleNEpuisePasLaPile() throws InterruptedException {
    var seen = new java.util.ArrayList<String>();
    var thread = new Thread(null, () -> {
      seen.add(text("=1" + "+1".repeat(990)));
      seen.add(text("=0" + "%".repeat(1900)));
      seen.add(text("=1/0" + "+1".repeat(900)));
      seen.add(text("=10-2-3%"));
    }, "petite pile", 256 * 1024);
    thread.start();
    thread.join();
    assertThat(seen).containsExactly("991", "0", "#DIV/0!", "7,97");
  }
}
