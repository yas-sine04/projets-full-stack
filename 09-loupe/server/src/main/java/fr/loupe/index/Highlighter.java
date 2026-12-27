package fr.loupe.index;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;

/** Retrouve dans un texte ce qui a répondu à une question. */
public final class Highlighter {
  /** Étendue à surligner ; leaf est le numéro de la condition satisfaite. */
  public record Mark(int start, int end, int leaf) {}

  /** Extrait : morceau du texte, avec ses surlignages comptés depuis son début. offset est sa place dans le texte. */
  public record Snippet(String text, int offset, List<Mark> marks) {}

  private Highlighter() {}

  public static List<Mark> marks(String text, Query query, int field) {
    var leaves = query.positive().filter(l -> l.field() < 0 || l.field() == field).toList();
    if (leaves.isEmpty()) return List.of();
    var starts = new HashMap<String, List<Integer>>();
    var prefixes = new ArrayList<Integer>();
    for (int i = 0; i < leaves.size(); i++) {
      if (leaves.get(i).prefix()) prefixes.add(i);
      else starts.computeIfAbsent(leaves.get(i).terms().getFirst(), k -> new ArrayList<>()).add(i);
    }
    var tokens = Analyzer.analyze(text);
    var marks = new ArrayList<Mark>();
    for (int t = 0; t < tokens.size(); t++) {
      var token = tokens.get(t);
      for (int leaf : starts.getOrDefault(token.term(), List.of())) {
        int end = end(tokens, t, leaves.get(leaf));
        if (end >= 0) marks.add(new Mark(token.start(), end, leaf));
      }
      for (int leaf : prefixes) if (token.term().startsWith(leaves.get(leaf).terms().getFirst())) marks.add(new Mark(token.start(), token.end(), leaf));
    }
    return merged(marks);
  }

  /** Fin de la suite de termes qui commence au mot t, ou -1. */
  private static int end(List<Analyzer.Token> tokens, int t, Query.Leaf leaf) {
    int at = t;
    for (int i = 1; i < leaf.terms().size(); i++) {
      int wanted = tokens.get(t).position() + leaf.places().get(i);
      while (at < tokens.size() && tokens.get(at).position() < wanted) at++;
      if (at == tokens.size() || tokens.get(at).position() != wanted || !tokens.get(at).term().equals(leaf.terms().get(i))) return -1;
    }
    return tokens.get(at).end();
  }

  private static List<Mark> merged(List<Mark> marks) {
    marks.sort(Comparator.comparingInt(Mark::start).thenComparing(Comparator.comparingInt(Mark::end).reversed()));
    var result = new ArrayList<Mark>();
    for (var m : marks) {
      if (!result.isEmpty() && m.start < result.getLast().end) {
        var last = result.removeLast();
        result.add(new Mark(last.start, Math.max(last.end, m.end), last.leaf));
      } else {
        result.add(m);
      }
    }
    return result;
  }

  /** Passage qui réunit le plus de conditions différentes ; à défaut de surlignage, le début du texte. */
  public static Snippet snippet(String text, List<Mark> marks, int length) {
    int first = 0;
    int bestKinds = 0;
    int bestCount = 0;
    for (int i = 0; i < marks.size(); i++) {
      var kinds = new HashSet<Integer>();
      int count = 0;
      for (int j = i; j < marks.size() && marks.get(j).end - marks.get(i).start <= length * 2 / 3; j++) {
        kinds.add(marks.get(j).leaf);
        count++;
      }
      if (kinds.size() > bestKinds || kinds.size() == bestKinds && count > bestCount) {
        first = i;
        bestKinds = kinds.size();
        bestCount = count;
      }
    }
    int from = marks.isEmpty() ? 0 : Math.max(0, marks.get(first).start - length / 4);
    // Commence et finit entre deux mots.
    if (from > 0) while (from < text.length() && from < marks.get(first).start && !Character.isWhitespace(text.charAt(from))) from++;
    while (from < text.length() && Character.isWhitespace(text.charAt(from))) from++;
    int to = Math.min(text.length(), from + length);
    if (to < text.length()) {
      int cut = to;
      while (cut > from + length / 2 && !Character.isWhitespace(text.charAt(cut))) cut--;
      if (cut > from + length / 2) to = cut;
      else if (Character.isLowSurrogate(text.charAt(to))) to--;
    }
    var inside = new ArrayList<Mark>();
    for (var m : marks) if (m.end > from && m.start < to) inside.add(new Mark(Math.max(0, m.start - from), Math.min(to, m.end) - from, m.leaf));
    return new Snippet(text.substring(from, to), from, inside);
  }
}
