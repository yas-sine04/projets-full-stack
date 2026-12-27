package fr.enclume.git;

import java.io.IOException;
import java.io.OutputStream;
import org.eclipse.jgit.api.ArchiveCommand;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.archive.ArchiveFormats;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;

/** Copie d'un commit au format tar, remise aux exécuteurs. */
public final class Archives {
  static {
    ArchiveFormats.registerAll();
  }

  private Archives() {}

  public static void tar(Repository r, RevCommit commit, OutputStream out) throws IOException {
    try {
      new ArchiveCommand(r).setTree(commit).setFormat("tar").setOutputStream(out).call();
    } catch (GitAPIException e) {
      throw new IOException(e);
    }
  }
}
