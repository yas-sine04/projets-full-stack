package fr.enclume.git;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import org.eclipse.jgit.revwalk.RevCommit;

public record CommitInfo(String sha, String title, String body, String author, Instant date, List<String> parents) {
  static CommitInfo of(RevCommit c) {
    var message = c.getFullMessage().strip();
    int cut = message.indexOf('\n');
    var author = c.getAuthorIdent();
    return new CommitInfo(c.name(), cut < 0 ? message : message.substring(0, cut).strip(), cut < 0 ? "" : message.substring(cut).strip(),
        author.getName(), author.getWhenAsInstant(), Arrays.stream(c.getParents()).map(RevCommit::name).toList());
  }
}
