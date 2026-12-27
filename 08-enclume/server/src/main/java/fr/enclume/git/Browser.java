package fr.enclume.git;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.eclipse.jgit.api.BlameCommand;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.diff.RawText;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.eclipse.jgit.treewalk.filter.AndTreeFilter;
import org.eclipse.jgit.treewalk.filter.PathFilter;
import org.eclipse.jgit.treewalk.filter.TreeFilter;

/** Lecture d'un dépôt : arborescence, fichiers, historique, auteurs, recherche. */
public final class Browser {
  public static final int MAX_TEXT = 1_000_000;
  private static final int MAX_HITS = 200;

  public enum Type { DIRECTORY, FILE, LINK, MODULE }

  public record Entry(String name, String path, Type type, long size) {}

  /** text vaut null si le fichier est binaire ou trop gros pour être affiché. */
  public record File(String path, String blob, long size, boolean binary, String text) {}

  public record Hit(String path, int line, String text) {}

  public record Hits(List<Hit> hits, boolean complete) {}

  /** Origine de chaque ligne : lines[i] est la position du commit dans commits. */
  public record Blame(List<CommitInfo> commits, List<Integer> lines) {}

  private Browser() {}

  /** Contenu d'un dossier, dossiers d'abord ; vide si le chemin n'est pas un dossier. */
  public static Optional<List<Entry>> directory(Repository r, RevCommit commit, String path) throws IOException {
    try (var walk = new TreeWalk(r)) {
      if (path.isEmpty()) walk.addTree(commit.getTree());
      else {
        try (var at = TreeWalk.forPath(r, path, commit.getTree())) {
          if (at == null || !at.isSubtree()) return Optional.empty();
          walk.addTree(at.getObjectId(0));
        }
      }
      var entries = new ArrayList<Entry>();
      while (walk.next()) {
        var mode = walk.getFileMode(0);
        var type = mode == FileMode.TREE ? Type.DIRECTORY : mode == FileMode.SYMLINK ? Type.LINK : mode == FileMode.GITLINK ? Type.MODULE : Type.FILE;
        long size = type == Type.FILE ? walk.getObjectReader().getObjectSize(walk.getObjectId(0), org.eclipse.jgit.lib.Constants.OBJ_BLOB) : 0;
        entries.add(new Entry(walk.getNameString(), path.isEmpty() ? walk.getNameString() : path + "/" + walk.getNameString(), type, size));
      }
      entries.sort(Comparator.comparing((Entry e) -> e.type() != Type.DIRECTORY).thenComparing(Entry::name, String.CASE_INSENSITIVE_ORDER));
      return Optional.of(entries);
    }
  }

  static Optional<ObjectId> blob(Repository r, RevCommit commit, String path) throws IOException {
    if (path.isEmpty()) return Optional.empty();
    try (var at = TreeWalk.forPath(r, path, commit.getTree())) {
      return at == null || at.isSubtree() || at.getFileMode(0) == FileMode.GITLINK ? Optional.empty() : Optional.of(at.getObjectId(0));
    }
  }

  public static Optional<File> file(Repository r, RevCommit commit, String path) throws IOException {
    var id = blob(r, commit, path);
    if (id.isEmpty()) return Optional.empty();
    var loader = r.open(id.get());
    if (loader.getSize() > MAX_TEXT) return Optional.of(new File(path, id.get().name(), loader.getSize(), true, null));
    byte[] bytes = loader.getBytes();
    boolean binary = RawText.isBinary(bytes);
    return Optional.of(new File(path, id.get().name(), bytes.length, binary, binary ? null : new String(bytes, StandardCharsets.UTF_8)));
  }

  public static Optional<org.eclipse.jgit.lib.ObjectLoader> raw(Repository r, RevCommit commit, String path) throws IOException {
    var id = blob(r, commit, path);
    return id.isEmpty() ? Optional.empty() : Optional.of(r.open(id.get()));
  }

  public static List<CommitInfo> history(Repository r, RevCommit from, String path, int skip, int count) throws IOException {
    try (var walk = new RevWalk(r)) {
      walk.markStart(walk.parseCommit(from));
      if (!path.isEmpty()) walk.setTreeFilter(AndTreeFilter.create(PathFilter.create(path), TreeFilter.ANY_DIFF));
      return take(walk, skip, count);
    }
  }

  /** Commits de to absents de from, du plus récent au plus ancien. */
  public static List<CommitInfo> between(Repository r, ObjectId from, ObjectId to, int count) throws IOException {
    try (var walk = new RevWalk(r)) {
      walk.markStart(walk.parseCommit(to));
      if (from != null) walk.markUninteresting(walk.parseCommit(from));
      return take(walk, 0, count);
    } catch (org.eclipse.jgit.errors.MissingObjectException e) {
      return List.of();
    }
  }

  private static List<CommitInfo> take(RevWalk walk, int skip, int count) throws IOException {
    var commits = new ArrayList<CommitInfo>();
    RevCommit c;
    while (commits.size() < count && (c = walk.next()) != null) if (skip-- <= 0) commits.add(CommitInfo.of(c));
    return commits;
  }

  public static CommitInfo info(RevCommit c) {
    return CommitInfo.of(c);
  }

  public static Optional<Blame> blame(Repository r, RevCommit commit, String path) throws IOException {
    var file = file(r, commit, path);
    if (file.isEmpty() || file.get().text() == null) return Optional.empty();
    try {
      var result = new BlameCommand(r).setStartCommit(commit).setFilePath(path).setFollowFileRenames(true).call();
      if (result == null) return Optional.empty();
      Map<String, Integer> index = new LinkedHashMap<>();
      var commits = new ArrayList<CommitInfo>();
      var lines = new ArrayList<Integer>();
      for (int i = 0; i < result.getResultContents().size(); i++) {
        var source = result.getSourceCommit(i);
        lines.add(index.computeIfAbsent(source.name(), x -> {
          commits.add(CommitInfo.of(source));
          return commits.size() - 1;
        }));
      }
      return Optional.of(new Blame(commits, lines));
    } catch (GitAPIException e) {
      throw new IOException(e);
    }
  }

  /** Recherche un texte dans tous les fichiers, sans tenir compte des majuscules, pendant un temps borné. */
  public static Hits search(Repository r, RevCommit commit, String text, long maxMillis) throws IOException {
    var wanted = text.toLowerCase(Locale.ROOT);
    long deadline = System.nanoTime() + maxMillis * 1_000_000;
    var hits = new ArrayList<Hit>();
    try (var walk = new TreeWalk(r)) {
      walk.addTree(commit.getTree());
      walk.setRecursive(true);
      while (walk.next()) {
        if (hits.size() >= MAX_HITS || System.nanoTime() > deadline) return new Hits(hits, false);
        if (walk.getFileMode(0) != FileMode.REGULAR_FILE && walk.getFileMode(0) != FileMode.EXECUTABLE_FILE) continue;
        var loader = walk.getObjectReader().open(walk.getObjectId(0));
        if (loader.getSize() > MAX_TEXT) continue;
        byte[] bytes = loader.getBytes();
        if (RawText.isBinary(bytes)) continue;
        var content = new String(bytes, StandardCharsets.UTF_8);
        if (!content.toLowerCase(Locale.ROOT).contains(wanted)) continue;
        int number = 0;
        for (var line : content.split("\n", -1)) {
          number++;
          if (line.toLowerCase(Locale.ROOT).contains(wanted) && hits.size() < MAX_HITS) hits.add(new Hit(walk.getPathString(), number, line.length() > 300 ? line.substring(0, 300) + "…" : line.stripTrailing()));
        }
      }
    }
    return new Hits(hits, true);
  }
}
