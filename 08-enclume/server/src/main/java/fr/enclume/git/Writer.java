package fr.enclume.git;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import org.eclipse.jgit.dircache.DirCache;
import org.eclipse.jgit.dircache.DirCacheEditor;
import org.eclipse.jgit.dircache.DirCacheEntry;
import org.eclipse.jgit.dircache.InvalidPathException;
import org.eclipse.jgit.lib.AnyObjectId;
import org.eclipse.jgit.lib.CommitBuilder;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.ObjectChecker;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.merge.MergeStrategy;
import org.eclipse.jgit.merge.ResolveMerger;
import org.eclipse.jgit.revwalk.RevCommit;

/** Création de commits directement dans un dépôt nu, sans copie de travail. */
public final class Writer {
  /** tree est null en cas de conflit. */
  public record Merge(ObjectId tree, List<String> conflicts) {}

  private Writer() {}

  /** Réunit deux branches en mémoire. Ne déplace aucune référence. */
  public static Merge merge(Repository r, RevCommit ours, RevCommit theirs) throws IOException {
    var merger = (ResolveMerger) MergeStrategy.RECURSIVE.newMerger(r, true);
    try {
      if (!merger.merge(ours, theirs)) {
        var paths = merger.getUnmergedPaths();
        return new Merge(null, paths == null || paths.isEmpty() ? List.of("(fichiers incompatibles)") : paths.stream().sorted().toList());
      }
      merger.getObjectInserter().flush();
      return new Merge(merger.getResultTreeId(), List.of());
    } finally {
      merger.getObjectInserter().close();
    }
  }

  public static ObjectId commit(Repository r, AnyObjectId tree, List<? extends AnyObjectId> parents, PersonIdent author, String message) throws IOException {
    var builder = new CommitBuilder();
    builder.setTreeId(tree);
    parents.forEach(builder::addParentId);
    builder.setAuthor(author);
    builder.setCommitter(author);
    builder.setEncoding(StandardCharsets.UTF_8);
    builder.setMessage(message.strip() + "\n");
    try (var inserter = r.newObjectInserter()) {
      var id = inserter.insert(builder);
      inserter.flush();
      return id;
    }
  }

  public static boolean validPath(String path) {
    try {
      var checker = new ObjectChecker().setSafeForWindows(true).setSafeForMacOS(true);
      checker.checkPath(path);
      return path.length() <= 500;
    } catch (org.eclipse.jgit.errors.CorruptObjectException e) {
      return false;
    }
  }

  /** Arbre de parent (null : dépôt vide) où un fichier est écrit, ou retiré si text est null. Vide si le chemin heurte un dossier ou un fichier. */
  public static Optional<ObjectId> treeWith(Repository r, RevCommit parent, String path, String text) throws IOException {
    try (var inserter = r.newObjectInserter(); var reader = r.newObjectReader()) {
      var cache = parent == null ? DirCache.newInCore() : DirCache.read(reader, parent.getTree());
      for (int i = path.indexOf('/'); i > 0; i = path.indexOf('/', i + 1)) if (cache.getEntry(path.substring(0, i)) != null) return Optional.empty();
      if (text != null && cache.getEntriesWithin(path).length > 0) return Optional.empty();
      var editor = cache.editor();
      if (text == null) editor.add(new DirCacheEditor.DeletePath(path));
      else {
        var blob = inserter.insert(Constants.OBJ_BLOB, text.getBytes(StandardCharsets.UTF_8));
        editor.add(new DirCacheEditor.PathEdit(path) {
          @Override
          public void apply(DirCacheEntry entry) {
            if (entry.getFileMode() != FileMode.EXECUTABLE_FILE) entry.setFileMode(FileMode.REGULAR_FILE);
            entry.setObjectId(blob);
          }
        });
      }
      editor.finish();
      var tree = cache.writeTree(inserter);
      inserter.flush();
      return Optional.of(tree);
    } catch (InvalidPathException e) {
      return Optional.empty();
    }
  }
}
