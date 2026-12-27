package fr.enclume.git;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.diff.DiffFormatter;
import org.eclipse.jgit.diff.Edit;
import org.eclipse.jgit.diff.EditList;
import org.eclipse.jgit.diff.HistogramDiff;
import org.eclipse.jgit.diff.RawText;
import org.eclipse.jgit.diff.RawTextComparator;
import org.eclipse.jgit.lib.AbbreviatedObjectId;
import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.patch.FileHeader;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.util.io.NullOutputStream;

/** Différences entre deux commits, et suivi d'une ligne d'une version à l'autre. */
public final class Diffs {
  private static final int CONTEXT = 3;
  private static final int MAX_FILES = 300;
  private static final int MAX_FILE_LINES = 2_000;
  private static final int MAX_LINES = 20_000;

  /** Ligne d'un bloc : before ou after vaut 0 quand la ligne n'existe pas de ce côté. */
  public record Line(int before, int after, String text) {}

  public record Hunk(List<Line> lines) {}

  /** omitted explique pourquoi le contenu n'est pas affiché ; null s'il l'est. */
  public record FileDiff(String change, String oldPath, String newPath, int added, int removed, List<Hunk> hunks, String omitted) {}

  public record Diff(List<FileDiff> files, int added, int removed, boolean truncated) {}

  private Diffs() {}

  /** from null : tout est nouveau (premier commit). */
  public static Diff between(Repository r, RevCommit from, RevCommit to) throws IOException {
    try (var formatter = new DiffFormatter(NullOutputStream.INSTANCE)) {
      formatter.setRepository(r);
      formatter.setDetectRenames(true);
      formatter.getRenameDetector().setRenameLimit(400);
      formatter.setBinaryFileThreshold(Browser.MAX_TEXT);
      var entries = formatter.scan(from == null ? null : from.getTree(), to.getTree());
      var files = new ArrayList<FileDiff>();
      int lines = 0;
      int added = 0;
      int removed = 0;
      for (var entry : entries.subList(0, Math.min(MAX_FILES, entries.size()))) {
        var file = file(r, formatter, entry, lines < MAX_LINES);
        lines += file.hunks().stream().mapToInt(h -> h.lines().size()).sum();
        added += file.added();
        removed += file.removed();
        files.add(file);
      }
      return new Diff(files, added, removed, entries.size() > MAX_FILES);
    }
  }

  private static FileDiff file(Repository r, DiffFormatter formatter, DiffEntry entry, boolean room) throws IOException {
    var oldPath = entry.getChangeType() == DiffEntry.ChangeType.ADD ? null : entry.getOldPath();
    var newPath = entry.getChangeType() == DiffEntry.ChangeType.DELETE ? null : entry.getNewPath();
    var change = entry.getChangeType().name();
    if (entry.getOldMode() == FileMode.GITLINK || entry.getNewMode() == FileMode.GITLINK) return new FileDiff(change, oldPath, newPath, 0, 0, List.of(), "Sous-module.");
    FileHeader header = formatter.toFileHeader(entry);
    if (header.getPatchType() != FileHeader.PatchType.UNIFIED) return new FileDiff(change, oldPath, newPath, 0, 0, List.of(), "Fichier binaire ou très volumineux.");
    var edits = header.toEditList();
    int removed = edits.stream().mapToInt(Edit::getLengthA).sum();
    int added = edits.stream().mapToInt(Edit::getLengthB).sum();
    if (!room || added + removed > MAX_FILE_LINES) return new FileDiff(change, oldPath, newPath, added, removed, List.of(), "Trop de modifications pour être affichées ici.");
    return new FileDiff(change, oldPath, newPath, added, removed, hunks(text(r, entry.getOldId()), text(r, entry.getNewId()), edits), null);
  }

  private static RawText text(Repository r, AbbreviatedObjectId id) throws IOException {
    if (id == null || !id.isComplete() || id.toObjectId().equals(org.eclipse.jgit.lib.ObjectId.zeroId())) return RawText.EMPTY_TEXT;
    return new RawText(r.open(id.toObjectId()).getBytes());
  }

  static List<Hunk> hunks(RawText before, RawText after, EditList edits) {
    var hunks = new ArrayList<Hunk>();
    for (int i = 0; i < edits.size(); ) {
      int last = i;
      while (last + 1 < edits.size() && edits.get(last + 1).getBeginA() - edits.get(last).getEndA() <= 2 * CONTEXT) last++;
      var lines = new ArrayList<Line>();
      int a = Math.max(0, edits.get(i).getBeginA() - CONTEXT);
      int b = Math.max(0, edits.get(i).getBeginB() - CONTEXT);
      for (; i <= last; i++) {
        var edit = edits.get(i);
        while (a < edit.getBeginA()) lines.add(new Line(++a, ++b, after.getString(b - 1)));
        while (a < edit.getEndA()) lines.add(new Line(++a, 0, before.getString(a - 1)));
        while (b < edit.getEndB()) lines.add(new Line(0, ++b, after.getString(b - 1)));
      }
      for (int end = Math.min(before.size(), a + CONTEXT); a < end; ) lines.add(new Line(++a, ++b, after.getString(b - 1)));
      hunks.add(new Hunk(lines));
    }
    return hunks;
  }

  /** Où se trouve dans to la ligne de from, si elle n'a pas été touchée. Numéros à partir de 1. */
  public static Optional<Integer> follow(Repository r, RevCommit from, RevCommit to, String path, int line) throws IOException {
    var before = Browser.blob(r, from, path);
    var after = Browser.blob(r, to, path);
    if (before.isEmpty() || after.isEmpty()) return Optional.empty();
    if (before.get().equals(after.get())) return Optional.of(line);
    var a = r.open(before.get());
    var b = r.open(after.get());
    if (a.getSize() > Browser.MAX_TEXT || b.getSize() > Browser.MAX_TEXT) return Optional.empty();
    return follow(new HistogramDiff().diff(RawTextComparator.DEFAULT, new RawText(a.getBytes()), new RawText(b.getBytes())), line);
  }

  static Optional<Integer> follow(EditList edits, int line) {
    int index = line - 1;
    int shift = 0;
    for (var edit : edits) {
      if (index < edit.getBeginA()) break;
      if (index < edit.getEndA()) return Optional.empty();
      shift = edit.getEndB() - edit.getEndA();
    }
    return Optional.of(line + shift);
  }

  /** Les quelques lignes qui mènent à une ligne commentée, gardées pour quand elle aura changé. */
  public static Optional<String> excerpt(Repository r, RevCommit commit, String path, int line) throws IOException {
    var file = Browser.file(r, commit, path);
    if (file.isEmpty() || file.get().text() == null) return Optional.empty();
    var lines = file.get().text().split("\n", -1);
    if (line < 1 || line > lines.length) return Optional.empty();
    var text = String.join("\n", List.of(lines).subList(Math.max(0, line - 3), line));
    return Optional.of(text.length() > 1_000 ? text.substring(0, 1_000) : text);
  }
}
