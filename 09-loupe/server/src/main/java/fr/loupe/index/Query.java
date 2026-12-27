package fr.loupe.index;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * Question analysée : tous les groupes sont exigés, un groupe est satisfait par l'une de ses conditions, et aucune des
 * conditions exclues ne doit l'être.
 *
 * <p>Écriture : {@code bail "état des lieux" -garage titre:avenant factur* loyer OU charges}
 */
public record Query(List<List<Leaf>> groups, List<Leaf> excluded) {
  public static final int MAX_LEAVES = 30;

  /** Une suite de termes à des places données (un seul : un mot), ou un début de mot. field vaut -1 pour tous les champs. */
  public record Leaf(int field, List<String> terms, List<Integer> places, boolean prefix, String written) {
    static Leaf word(int field, String term, String written) {
      return new Leaf(field, List.of(term), List.of(0), false, written);
    }
  }

  public boolean isEmpty() {
    return groups.isEmpty() && excluded.isEmpty();
  }

  public Stream<Leaf> positive() {
    return groups.stream().flatMap(List::stream);
  }

  public static Query parse(String text) {
    var groups = new ArrayList<List<Leaf>>();
    var excluded = new ArrayList<Leaf>();
    boolean or = false;
    int leaves = 0;
    int i = 0;
    while (i < text.length() && leaves < MAX_LEAVES) {
      if (Character.isWhitespace(text.charAt(i))) {
        i++;
        continue;
      }
      boolean not = text.charAt(i) == '-' && i + 1 < text.length() && !Character.isWhitespace(text.charAt(i + 1));
      if (not) i++;
      int field = -1;
      if (text.regionMatches(true, i, "titre:", 0, 6)) {
        field = Segment.TITLE;
        i += 6;
      }
      int start = i;
      boolean quoted = i < text.length() && quote(text.charAt(i));
      if (quoted) {
        i++;
        while (i < text.length() && !quote(text.charAt(i))) i++;
        i = Math.min(i + 1, text.length());
      } else {
        while (i < text.length() && !Character.isWhitespace(text.charAt(i)) && !quote(text.charAt(i))) i++;
      }
      var written = text.substring(start, i);
      if (!quoted && !not && field < 0 && written.equals("OU") && !groups.isEmpty()) {
        or = true;
        continue;
      }
      var leaf = leaf(field, written, quoted);
      if (leaf == null) continue; // ponctuation ou mots vides : rien à chercher
      leaves++;
      if (not) excluded.add(leaf);
      else if (or) groups.getLast().add(leaf);
      else groups.add(new ArrayList<>(List.of(leaf)));
      or = false;
    }
    return new Query(groups.stream().map(List::copyOf).toList(), List.copyOf(excluded));
  }

  private static Leaf leaf(int field, String written, boolean quoted) {
    if (!quoted && written.endsWith("*")) {
      var start = Analyzer.fold(written.substring(0, written.length() - 1).replaceAll("^.*['’]", ""));
      if (start.length() >= 2 && start.chars().allMatch(Character::isLetterOrDigit)) return new Leaf(field, List.of(start), List.of(0), true, written);
    }
    var tokens = Analyzer.analyze(written);
    if (tokens.isEmpty()) return null;
    // « porte-fenêtre » ou « 12/05/2024 » sans guillemets : les morceaux se suivent, comme dans une expression.
    int first = tokens.getFirst().position();
    return new Leaf(field, tokens.stream().map(Analyzer.Token::term).toList(), tokens.stream().map(t -> t.position() - first).toList(), false, written);
  }

  private static boolean quote(char c) {
    return c == '"' || c == '«' || c == '»' || c == '“' || c == '”';
  }
}
