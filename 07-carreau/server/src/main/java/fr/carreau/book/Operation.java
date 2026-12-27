package fr.carreau.book;

import fr.carreau.engine.Ref;
import fr.carreau.engine.Structure;
import java.util.List;
import java.util.UUID;

/**
 * Modification demandée par un navigateur : une insertion ou suppression, des contenus de cellules, ou les deux
 * quand il s'agit d'une annulation.
 *
 * @param base version de la feuille que l'utilisateur avait sous les yeux
 */
public record Operation(UUID id, long base, Structure structure, List<Edit> edits) {
  /**
   * Nouveau contenu d'une cellule.
   *
   * @param expected si non nul, la modification n'a lieu que si la cellule contient encore ce texte
   */
  public record Edit(Ref ref, String input, String expected) {}
}
