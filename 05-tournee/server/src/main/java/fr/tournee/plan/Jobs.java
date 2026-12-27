package fr.tournee.plan;

import fr.tournee.ApiException;
import fr.tournee.plan.Progress.State;
import fr.tournee.solver.Solution;
import fr.tournee.solver.SolutionChecker;
import fr.tournee.solver.Solver;
import io.quarkus.runtime.ShutdownEvent;
import io.smallrye.mutiny.Multi;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

/**
 * Calculs en cours. Le calcul occupe un cœur en continu : il a ses propres threads, en nombre limité, pour que
 * le site continue de répondre quand plusieurs personnes optimisent en même temps.
 */
@ApplicationScoped
class Jobs {
  static final int MAX_PER_ACCOUNT = 2;
  static final int MAX_TOTAL = 50;
  private static final Logger LOG = Logger.getLogger(Jobs.class);

  private final Plans plans;
  private final ExecutorService threads;
  private final Map<Long, Job> byPlan = new HashMap<>();
  private boolean closing;

  Jobs(Plans plans, @ConfigProperty(name = "tournee.solver-threads") int threads) {
    this.plans = plans;
    int count = threads > 0 ? threads : Math.max(1, Runtime.getRuntime().availableProcessors() - 1);
    this.threads = Executors.newFixedThreadPool(count, Thread.ofPlatform().name("solver-", 0).priority(Thread.MIN_PRIORITY).factory());
  }

  synchronized void start(long account, Plan plan, long limitMillis) {
    if (closing) throw new ApiException(503, "CLOSING", "Le serveur redémarre. Réessayez dans un instant.");
    if (byPlan.containsKey(plan.id())) throw new ApiException(409, "ALREADY_RUNNING", "Un calcul est déjà en cours pour cette journée.");
    if (byPlan.values().stream().filter(j -> j.account == account).count() >= MAX_PER_ACCOUNT) {
      throw new ApiException(409, "TOO_MANY_JOBS", "Deux calculs sont déjà en cours. Attendez la fin de l'un d'eux.");
    }
    if (byPlan.size() >= MAX_TOTAL) throw new ApiException(503, "BUSY", "Le service est très demandé. Réessayez dans une minute.");
    var job = new Job(account, plan, limitMillis);
    byPlan.put(plan.id(), job);
    threads.execute(() -> run(job));
  }

  /** Arrête le calcul en gardant la meilleure solution trouvée. Sans effet s'il n'y en a pas. */
  synchronized void stop(long planId) {
    var job = byPlan.get(planId);
    if (job != null) job.stop();
  }

  synchronized Multi<Progress> follow(long planId) {
    var job = byPlan.get(planId);
    return job == null ? Multi.createFrom().item(Progress.NONE) : job.follow();
  }

  private void run(Job job) {
    var state = State.FAILED;
    Solution solution = null;
    long iterations = 0;
    try {
      job.started();
      var problem = job.plan.content().toProblem();
      var solver = new Solver(problem, job.plan.id());
      solution = solver.solve(new Solver.Limits(job.limitMillis, Long.MAX_VALUE), job::isStopped, s -> job.update(State.RUNNING, solver.iterations(), s));
      iterations = solver.iterations();
      SolutionChecker.check(problem, solution);
      state = plans.saveSolution(job.plan, solution) ? State.DONE : State.DISCARDED;
    } catch (RuntimeException e) {
      LOG.errorf(e, "Échec du calcul de la journée %d", job.plan.id());
    } finally {
      // Retiré avant d'annoncer la fin : le navigateur peut aussitôt relancer un calcul.
      synchronized (this) {
        byPlan.remove(job.plan.id());
      }
      job.update(state, iterations, state == State.DONE ? solution : null);
    }
  }

  /** À l'arrêt du serveur, chaque calcul enregistre ce qu'il a trouvé de mieux. */
  void onShutdown(@Observes ShutdownEvent event) throws InterruptedException {
    synchronized (this) {
      closing = true;
      byPlan.values().forEach(Job::stop);
    }
    threads.shutdown();
    if (!threads.awaitTermination(10, TimeUnit.SECONDS)) LOG.warn("Des calculs n'ont pas pu se terminer");
  }
}
