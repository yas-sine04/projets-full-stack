package fr.carreau.book;

import fr.carreau.ApiException;
import fr.carreau.book.Operation.Edit;
import fr.carreau.engine.Ref;
import fr.carreau.engine.Rewriter;
import fr.carreau.engine.Sheet;
import fr.carreau.engine.Structure;
import fr.carreau.engine.TooHeavyException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Feuille ouverte en mémoire. Les modifications s'appliquent une par une ; celle qui a été préparée sur une version
 * plus ancienne est d'abord adaptée aux lignes et colonnes insérées ou supprimées depuis.
 *
 * <p>La classe ne connaît ni la base de données ni le réseau. L'appelant en garantit l'usage par un seul fil à la fois.
 */
final class LiveBook {
  /**
   * Effet d'une modification.
   *
   * @param structure insertion ou suppression réellement effectuée, ou null
   * @param inputs contenus à enregistrer ; un texte vide efface la cellule
   * @param changed cellules à réafficher, dans les coordonnées d'arrivée
   * @param undo ce qui annule la modification
   */
  record Applied(long version, Structure structure, Map<Ref, String> inputs, Set<Ref> changed, Undo undo) {}

  record Undo(Structure structure, List<Edit> edits) {}

  private Sheet sheet;
  private long version;
  private final NavigableMap<Long, Structure> structures;

  LiveBook(long version, Map<Ref, String> inputs, NavigableMap<Long, Structure> structures) {
    this.version = version;
    this.sheet = new Sheet(inputs);
    this.structures = new TreeMap<>(structures);
  }

  long version() {
    return version;
  }

  Sheet sheet() {
    return sheet;
  }

  Applied apply(Operation operation) {
    if (operation.base() < 0 || operation.base() > version) throw ApiException.invalid("Version inconnue. Rechargez la page.");
    var since = structures.tailMap(operation.base(), false).values();
    if (operation.structure() == null) return edit(adapt(operation.edits(), since));
    if (operation.edits().isEmpty()) {
      var structure = operation.structure();
      for (var earlier : since) {
        if (structure == null) break;
        structure = adapt(structure, earlier);
      }
      return structure == null ? edit(List.of()) : restructure(structure, List.of());
    }
    if (!since.isEmpty()) throw new ApiException(409, "OUTDATED", "Annulation impossible : quelqu'un a inséré ou supprimé des lignes ou des colonnes entre-temps.");
    return restructure(operation.structure(), operation.edits());
  }

  // Adaptation des modifications en retard

  private static List<Edit> adapt(List<Edit> edits, Iterable<Structure> since) {
    var adapted = edits;
    for (var structure : since) {
      var next = new ArrayList<Edit>();
      for (var edit : adapted) {
        var ref = structure.move(edit.ref());
        // La cellule a été supprimée entre-temps : il n'y a plus d'endroit où écrire.
        if (ref == null) continue;
        next.add(new Edit(ref, Rewriter.follow(edit.input(), structure), edit.expected() == null ? null : Rewriter.follow(edit.expected(), structure)));
      }
      adapted = next;
    }
    return adapted;
  }

  /** Renvoie null si tout ce qu'il fallait supprimer l'a déjà été. */
  static Structure adapt(Structure s, Structure earlier) {
    if (s.axis() != earlier.axis()) return s;
    if (s.insert()) {
      int at = s.index();
      if (earlier.insert()) at += earlier.index() <= at ? earlier.count() : 0;
      else if (at > earlier.index()) at = Math.max(earlier.index(), at - earlier.count());
      return shifted(s, at, s.count());
    }
    int end = s.index() + s.count();
    if (earlier.insert()) {
      if (earlier.index() >= end) return s;
      if (earlier.index() > s.index()) {
        throw new ApiException(409, "OUTDATED", "Rien n'a été supprimé : quelqu'un vient d'insérer du contenu au milieu de votre sélection. Vérifiez, puis recommencez.");
      }
      return shifted(s, s.index() + earlier.count(), s.count());
    }
    int gone = earlier.index() + earlier.count();
    int overlap = Math.max(0, Math.min(end, gone) - Math.max(s.index(), earlier.index()));
    if (overlap == s.count()) return null;
    int before = Math.max(0, Math.min(s.index(), gone) - earlier.index());
    return shifted(s, s.index() - before, s.count() - overlap);
  }

  private static Structure shifted(Structure s, int index, int count) {
    try {
      return new Structure(s.axis(), s.insert(), index, count);
    } catch (IllegalArgumentException e) {
      throw full();
    }
  }

  private static ApiException full() {
    return new ApiException(409, "FULL", "La feuille est pleine : des cellules remplies en sortiraient.");
  }

  // Application

  private Applied edit(List<Edit> edits) {
    var inputs = accepted(edits, sheet::input);
    var undo = new ArrayList<Edit>();
    inputs.forEach((ref, input) -> undo.add(new Edit(ref, sheet.input(ref), input)));
    var changed = calculate(() -> sheet.set(inputs));
    return new Applied(++version, null, inputs, new TreeSet<>(changed), new Undo(null, undo));
  }

  private Applied restructure(Structure structure, List<Edit> edits) {
    var before = sheet.inputs();
    Map<Ref, String> after;
    try {
      after = sheet.restructured(structure);
    } catch (IllegalStateException e) {
      throw full();
    }
    var restored = accepted(edits, ref -> after.getOrDefault(ref, ""));
    restored.forEach((ref, input) -> {
      if (input.isEmpty()) after.remove(ref);
      else after.put(ref, input);
    });
    var next = calculate(() -> new Sheet(after));

    // Seules les cellules qui diffèrent d'un simple déplacement sont à renvoyer.
    var changed = new TreeSet<Ref>();
    var seen = new HashSet<Ref>();
    for (var from : before.keySet()) {
      var to = structure.move(from);
      if (to == null) continue;
      seen.add(to);
      if (!sheet.view(from).equals(next.view(to))) changed.add(to);
    }
    for (var ref : after.keySet()) if (!seen.contains(ref)) changed.add(ref);

    var undo = undo(structure, before, next);
    sheet = next;
    structures.put(++version, structure);
    return new Applied(version, structure, after, changed, undo);
  }

  /** L'inverse d'une suppression réinsère les lignes, puis rétablit leur contenu et les formules devenues #REF!. */
  private static Undo undo(Structure structure, Map<Ref, String> before, Sheet next) {
    var inverse = structure.inverse();
    var back = new HashMap<Ref, String>();
    next.inputs().forEach((ref, input) -> {
      var to = inverse.move(ref);
      if (to != null) back.put(to, Rewriter.follow(input, inverse));
    });
    var edits = new ArrayList<Edit>();
    before.forEach((ref, input) -> {
      var got = back.getOrDefault(ref, "");
      if (!input.equals(got)) edits.add(new Edit(ref, input, got));
    });
    back.forEach((ref, input) -> {
      if (!before.containsKey(ref)) edits.add(new Edit(ref, "", input));
    });
    return new Undo(inverse, edits);
  }

  /** Écarte les modifications conditionnelles dont la cellule a changé, et celles qui ne changent rien. */
  private static Map<Ref, String> accepted(List<Edit> edits, Function<Ref, String> current) {
    var inputs = new LinkedHashMap<Ref, String>();
    for (var edit : edits) {
      var now = inputs.getOrDefault(edit.ref(), current.apply(edit.ref()));
      if (edit.expected() != null && !edit.expected().equals(now)) continue;
      if (!edit.input().equals(now)) inputs.put(edit.ref(), edit.input());
    }
    return inputs;
  }

  private static <T> T calculate(Supplier<T> work) {
    try {
      return work.get();
    } catch (TooHeavyException e) {
      throw new ApiException(422, "TOO_HEAVY", "Cette modification rendrait la feuille trop lourde à calculer : ses formules liraient plus de dix millions de cellules.");
    }
  }
}
