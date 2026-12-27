package fr.enclume.code;

import fr.enclume.git.GitStore;
import fr.enclume.repo.Repositories;
import fr.enclume.ticket.PullSync;
import org.eclipse.jgit.api.Git;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Entretien périodique des dépôts. */
@Component
class Upkeep {
  private static final Logger LOG = LoggerFactory.getLogger(Upkeep.class);
  private final Repositories repositories;
  private final GitStore git;
  private final PullSync sync;

  Upkeep(Repositories repositories, GitStore git, PullSync sync) {
    this.repositories = repositories;
    this.git = git;
    this.sync = sync;
  }

  /** Au démarrage puis toutes les dix minutes : reprend ce qu'un arrêt aurait interrompu. */
  @Scheduled(initialDelay = 0, fixedDelay = 600_000)
  void catchUp() {
    try {
      repositories.eraseRemoved();
    } catch (RuntimeException e) {
      LOG.error("Effacement des dépôts supprimés", e);
    }
    sync.syncAll();
  }

  /** Regroupe les objets et retire ceux que plus rien ne désigne depuis deux semaines. */
  @Scheduled(cron = "0 17 3 * * *")
  void compact() {
    for (long id : repositories.ids()) {
      try (var repository = git.open(id); var commands = new Git(repository)) {
        commands.gc().call();
      } catch (Exception e) {
        LOG.error("Compactage du dépôt {}", id, e);
      }
    }
  }
}
