package fr.enclume.git;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.lib.StoredConfig;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;

/** Les dépôts nus, rangés sur le disque par identifiant : renommer un dépôt ne déplace rien. */
public final class GitStore {
  public interface Work<T> {
    T on(Repository repository) throws IOException;
  }

  private final Path root;
  private final ConcurrentHashMap<Long, ReentrantLock> locks = new ConcurrentHashMap<>();

  public GitStore(Path root) {
    this.root = root.toAbsolutePath();
    try {
      Files.createDirectories(root);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private Path path(long id) {
    return root.resolve(id + ".git");
  }

  public Repository open(long id) throws IOException {
    return new FileRepositoryBuilder().setGitDir(path(id).toFile()).setBare().setMustExist(true).build();
  }

  public <T> T with(long id, Work<T> work) {
    try (var repository = open(id)) {
      return work.on(repository);
    } catch (IOException e) {
      throw new UncheckedIOException("Dépôt " + id, e);
    }
  }

  /** Une seule fusion ou synchronisation à la fois par dépôt. Les envois Git, eux, sont départagés par Git. */
  public ReentrantLock lock(long id) {
    return locks.computeIfAbsent(id, x -> new ReentrantLock());
  }

  public void create(long id, String defaultBranch) {
    try (var repository = new FileRepositoryBuilder().setGitDir(path(id).toFile()).setBare().build()) {
      repository.create(true);
      repository.updateRef(Constants.HEAD).link(Constants.R_HEADS + defaultBranch);
      StoredConfig config = repository.getConfig();
      config.setBoolean("core", null, "logAllRefUpdates", true);
      config.save();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  public void setDefaultBranch(long id, String branch) {
    with(id, r -> r.updateRef(Constants.HEAD).link(Constants.R_HEADS + branch));
  }

  public void delete(long id) {
    if (!Files.exists(path(id))) return;
    try (var files = Files.walk(path(id))) {
      for (var file : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(file);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    locks.remove(id);
  }
}
