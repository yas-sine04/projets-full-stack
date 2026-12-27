package fr.roque.play;

import fr.roque.chess.Board;
import fr.roque.chess.San;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

/** Les noms des ouvertures, reconnues par la position atteinte et non par l'ordre des coups. Liste CC0 de lichess-org/chess-openings. */
public final class Openings {
  public record Opening(String eco, String name) {}
  private static final Map<String, Opening> BY_POSITION = new HashMap<>();
  // Le genre et l'ordre des mots changent en français : les familles courantes sont traduites une à une.
  private static final Map<String, String> FAMILIES = Map.ofEntries(
      e("Sicilian Defense", "Défense sicilienne"), e("Ruy Lopez", "Partie espagnole"), e("French Defense", "Défense française"), e("Queen's Gambit Declined", "Gambit dame refusé"), e("Queen's Gambit Accepted", "Gambit dame accepté"), e("Queen's Gambit", "Gambit dame"),
      e("Italian Game", "Partie italienne"), e("English Opening", "Partie anglaise"), e("King's Gambit Accepted", "Gambit roi accepté"), e("King's Gambit Declined", "Gambit roi refusé"), e("King's Gambit", "Gambit roi"), e("King's Indian Defense", "Défense est-indienne"), e("Caro-Kann Defense", "Défense Caro-Kann"),
      e("Nimzo-Indian Defense", "Défense nimzo-indienne"), e("Queen's Pawn Game", "Partie du pion dame"), e("Semi-Slav Defense", "Défense semi-slave"), e("Slav Defense", "Défense slave"), e("Dutch Defense", "Défense hollandaise"), e("Queen's Indian Defense", "Défense ouest-indienne"), e("Scotch Game", "Partie écossaise"), e("Indian Defense", "Défense indienne"),
      e("Petrov's Defense", "Défense russe"), e("Four Knights Game", "Partie des quatre cavaliers"), e("Three Knights Opening", "Partie des trois cavaliers"), e("Scandinavian Defense", "Défense scandinave"), e("Vienna Game", "Partie viennoise"), e("Bishop's Opening", "Partie du fou"), e("Modern Defense", "Défense moderne"),
      e("King's Pawn Game", "Partie du pion roi"), e("King's Pawn Opening", "Partie du pion roi"), e("King's Knight Opening", "Ouverture du cavalier roi"), e("Catalan Opening", "Partie catalane"), e("Polish Opening", "Ouverture polonaise"), e("Polish Defense", "Défense polonaise"), e("Bogo-Indian Defense", "Défense bogo-indienne"), e("King's Indian Attack", "Attaque est-indienne"), e("Hungarian Opening", "Ouverture hongroise"),
      e("Center Game", "Partie du centre"), e("Center Game Accepted", "Partie du centre acceptée"), e("Latvian Gambit", "Gambit letton"), e("Latvian Gambit Accepted", "Gambit letton accepté"), e("Old Indian Defense", "Vieille défense indienne"), e("East Indian Defense", "Défense est-indienne"), e("Elephant Gambit", "Gambit éléphant"), e("Danish Gambit", "Gambit danois"), e("Danish Gambit Accepted", "Gambit danois accepté"), e("Danish Gambit Declined", "Gambit danois refusé"),
      e("Portuguese Opening", "Ouverture portugaise"), e("English Defense", "Défense anglaise"), e("Lion Defense", "Défense du lion"), e("Rat Defense", "Défense du rat"), e("London System", "Système de Londres"), e("Mexican Defense", "Défense mexicaine"), e("Czech Defense", "Défense tchèque"), e("Australian Defense", "Défense australienne"));
  private static final Map<String, String> WORDS = Map.ofEntries(e("Classical", "classique"), e("Modern", "moderne"), e("Exchange", "d'échange"), e("Advance", "d'avance"), e("Closed", "fermée"), e("Open", "ouverte"), e("Normal", "normale"), e("Old", "ancienne"), e("Accelerated Dragon", "du dragon accéléré"), e("Dragon", "du dragon"), e("Hyperaccelerated Dragon", "du dragon hyperaccéléré"),
      e("Four Knights", "des quatre cavaliers"), e("Two Knights", "des deux cavaliers"), e("Three Knights", "des trois cavaliers"), e("Berlin", "berlinoise"), e("Dutch", "hollandaise"), e("Italian", "italienne"), e("Spanish", "espagnole"), e("Russian", "russe"), e("English", "anglaise"), e("Hungarian", "hongroise"), e("French", "française"), e("Scotch", "écossaise"), e("Symmetrical", "symétrique"), e("Central", "centrale"), e("Quiet", "tranquille"), e("Main", "principale"), e("Vienna", "viennoise"), e("King's Knight", "du cavalier roi"), e("Queen's Knight", "du cavalier dame"), e("Bishop's", "du fou"), e("Delayed", "différée"), e("Orthodox", "orthodoxe"), e("Traditional", "traditionnelle"), e("Semi-Classical", "semi-classique"));
  private static final Map<String, String> KINDS = Map.of("Variation", "variante", "Attack", "attaque", "Defense", "défense", "Gambit", "gambit", "System", "système", "Line", "ligne", "Countergambit", "contre-gambit", "Opening", "ouverture", "Game", "partie", "Formation", "formation");
  private static final Pattern KIND = Pattern.compile("(.+?) (Variation|Attack|Defense|Gambit|System|Line|Countergambit|Opening|Game|Formation)( Accepted| Declined)?");
  private static Map.Entry<String, String> e(String a, String b) { return Map.entry(a, b); }
  private static String kind(String t) {
    var m = KIND.matcher(t);
    if (!m.matches()) return t;
    var word = WORDS.getOrDefault(m.group(1), m.group(1));
    if (m.group(2).matches("Gambit|System|Countergambit")) word = word.replaceAll("(?<=[a-zé])ne$", "n").replaceAll("ée$", "é").replaceAll("aise$", "ais").replaceAll("ouverte$", "ouvert");
    return KINDS.get(m.group(2)) + " " + word + (m.group(3) == null ? "" : m.group(3).equals(" Accepted") ? " accepté" : " refusé");
  }
  static String french(String name) {
    var p = name.split(": ", 2);
    var family = p[0].split(", ", 2);
    var head = FAMILIES.get(family[0]);
    if (head == null) { head = kind(family[0]); head = Character.toUpperCase(head.charAt(0)) + head.substring(1); }
    var rest = new StringBuilder();
    for (var part : p.length > 1 ? p[1].split(", ") : new String[0]) rest.append(rest.isEmpty() ? " : " : ", ").append(kind(part));
    return head + rest;
  }

  static {
    try (var in = new BufferedReader(new InputStreamReader(Openings.class.getResourceAsStream("/ouvertures.tsv"), StandardCharsets.UTF_8))) {
      for (String l; (l = in.readLine()) != null;) {
        var c = l.split("\t");
        var b = new Board();
        for (var w : c[2].split(" ")) {
          if (w.endsWith(".")) continue;
          int m = San.read(b, w);
          if (m == 0) throw new IllegalStateException("Ouverture illisible : " + l);
          b.make(m);
        }
        BY_POSITION.put(key(b), new Opening(c[0], french(c[1])));
      }
    } catch (IOException e) { throw new UncheckedIOException(e); }
  }
  private static String key(Board b) { var f = b.fen(); return f.substring(0, f.indexOf(' ')) + (b.turn == Board.WHITE ? "w" : "b"); }
  private Openings() {}
  public static int size() { return BY_POSITION.size(); }
  public static Opening of(Board b) { return BY_POSITION.get(key(b)); }
}
