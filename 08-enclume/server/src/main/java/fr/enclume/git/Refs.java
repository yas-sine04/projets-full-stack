package fr.enclume.git;

import java.io.IOException;
import java.util.Optional;
import java.util.TreeMap;
import org.eclipse.jgit.lib.AnyObjectId;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.RefUpdate;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.revwalk.filter.RevFilter;

/** Branches, étiquettes et liens de parenté. */
public final class Refs {
  private Refs() {}

  public static boolean validBranch(String name) {
    return name != null && name.length() <= 200 && !name.startsWith("-") && Repository.isValidRefName(Constants.R_HEADS + name);
  }

  public static Optional<RevCommit> branch(Repository r, String name) throws IOException {
    return validBranch(name) ? commit(r, r.exactRef(Constants.R_HEADS + name)) : Optional.empty();
  }

  private static Optional<RevCommit> commit(Repository r, Ref ref) throws IOException {
    return ref == null || ref.getObjectId() == null ? Optional.empty() : commit(r, ref.getObjectId());
  }

  public static Optional<RevCommit> commit(Repository r, AnyObjectId id) throws IOException {
    try (var walk = new RevWalk(r)) {
      return Optional.of(walk.parseCommit(id));
    } catch (org.eclipse.jgit.errors.MissingObjectException | org.eclipse.jgit.errors.IncorrectObjectTypeException e) {
      return Optional.empty();
    }
  }

  /** Branche, étiquette ou identifiant de commit. N'interprète pas les expressions de Git (HEAD~3, :/texte…). */
  public static Optional<RevCommit> resolve(Repository r, String name) throws IOException {
    var branch = branch(r, name);
    if (branch.isPresent()) return branch;
    if (Repository.isValidRefName(Constants.R_TAGS + name)) {
      var tag = commit(r, r.exactRef(Constants.R_TAGS + name));
      if (tag.isPresent()) return tag;
    }
    if (!name.matches("[0-9a-f]{7,40}")) return Optional.empty();
    if (name.length() == 40) return commit(r, ObjectId.fromString(name));
    try (var reader = r.newObjectReader()) {
      var found = reader.resolve(org.eclipse.jgit.lib.AbbreviatedObjectId.fromString(name));
      return found.size() == 1 ? commit(r, found.iterator().next()) : Optional.empty();
    }
  }

  /** Commit désigné par chaque branche et étiquette, nom complet. */
  public static TreeMap<String, String> all(Repository r) throws IOException {
    var all = new TreeMap<String, String>();
    for (var prefix : new String[] {Constants.R_HEADS, Constants.R_TAGS}) {
      for (var ref : r.getRefDatabase().getRefsByPrefix(prefix)) if (ref.getObjectId() != null) all.put(ref.getName(), ref.getObjectId().name());
    }
    return all;
  }

  public static Optional<RevCommit> mergeBase(Repository r, AnyObjectId a, AnyObjectId b) throws IOException {
    try (var walk = new RevWalk(r)) {
      walk.setRevFilter(RevFilter.MERGE_BASE);
      walk.markStart(walk.parseCommit(a));
      walk.markStart(walk.parseCommit(b));
      return Optional.ofNullable(walk.next());
    }
  }

  public static boolean isAncestor(Repository r, AnyObjectId ancestor, AnyObjectId descendant) throws IOException {
    try (var walk = new RevWalk(r)) {
      return walk.isMergedInto(walk.parseCommit(ancestor), walk.parseCommit(descendant));
    } catch (org.eclipse.jgit.errors.MissingObjectException e) {
      return false;
    }
  }

  /** Déplace une référence seulement si elle vaut encore expected (null : n'existe pas encore). */
  public static boolean move(Repository r, String ref, AnyObjectId expected, AnyObjectId to, PersonIdent by, String reason) throws IOException {
    var update = r.updateRef(ref);
    update.setExpectedOldObjectId(expected == null ? ObjectId.zeroId() : expected);
    update.setNewObjectId(to);
    update.setForceUpdate(true);
    update.setRefLogIdent(by);
    update.setRefLogMessage(reason, false);
    var result = update.update();
    return switch (result) {
      case NEW, FAST_FORWARD, FORCED, NO_CHANGE -> true;
      case LOCK_FAILURE, REJECTED -> false;
      default -> throw new IOException("Déplacement de " + ref + " impossible : " + result);
    };
  }

  public static void delete(Repository r, String ref) throws IOException {
    var update = r.updateRef(ref);
    update.setForceUpdate(true);
    var result = update.delete();
    if (result != RefUpdate.Result.FORCED && result != RefUpdate.Result.NEW && result != RefUpdate.Result.FAST_FORWARD && result != RefUpdate.Result.NO_CHANGE) {
      throw new IOException("Suppression de " + ref + " impossible : " + result);
    }
  }
}
