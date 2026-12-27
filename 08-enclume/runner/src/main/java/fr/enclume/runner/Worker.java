package fr.enclume.runner;

import java.io.IOException;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/** Prend des travaux et les mène à leur terme, plusieurs à la fois. */
final class Worker {
  private final Server server;
  private final Sandbox sandbox;
  private final int count;
  private final List<Thread> threads = new ArrayList<>();
  private volatile boolean stopping;

  Worker(Server server, Sandbox sandbox, int count) {
    this.server = server;
    this.sandbox = sandbox;
    this.count = count;
  }

  void run() throws InterruptedException {
    synchronized (threads) {
      for (int i = 0; i < count && !stopping; i++) threads.add(Thread.ofVirtual().start(this::loop));
    }
    for (var thread : List.copyOf(threads)) thread.join();
  }

  /** Rend les travaux en cours au serveur, qui les confiera à un autre exécuteur. */
  void stop(Duration patience) {
    stopping = true;
    synchronized (threads) {
      threads.forEach(Thread::interrupt);
    }
    long deadline = System.nanoTime() + patience.toNanos();
    for (var thread : List.copyOf(threads)) {
      try {
        thread.join(Duration.ofNanos(Math.max(1, deadline - System.nanoTime())));
      } catch (InterruptedException e) {
        return;
      }
    }
  }

  private void loop() {
    long pause = 1_000;
    while (!stopping) {
      try {
        var job = server.claim();
        pause = 1_000;
        if (job.isPresent()) execute(job.get());
      } catch (InterruptedException e) {
        // Repasse par la condition de la boucle.
      } catch (Exception e) {
        Main.log("Serveur injoignable ou refus : " + e.getMessage());
        try {
          Thread.sleep(pause);
        } catch (InterruptedException x) {
          continue;
        }
        pause = Math.min(30_000, pause * 2);
      }
    }
  }

  private void execute(Job job) {
    Main.log("#" + job.id() + " " + job.repository() + " : " + job.name());
    var running = new AtomicReference<Sandbox.Run>();
    var log = new LogSender(server, job, () -> {
      var run = running.get();
      if (run != null) run.kill();
    });
    boolean success = false;
    var detail = "";
    try {
      var source = Files.createTempFile("enclume-", ".tar");
      try {
        server.source(job, source);
        running.set(sandbox.start(job, source, log::write));
      } finally {
        Files.deleteIfExists(source);
      }
      var run = running.get();
      // L'annulation a pu arriver pendant la préparation.
      if (log.lost()) run.kill();
      var timedOut = new java.util.concurrent.atomic.AtomicBoolean();
      var timer = Thread.startVirtualThread(() -> {
        try {
          Thread.sleep(Duration.ofMinutes(job.timeoutMinutes()));
          timedOut.set(true);
          run.kill();
        } catch (InterruptedException e) {
          // Terminé à temps.
        }
      });
      int code = run.await();
      timer.interrupt();
      success = code == 0 && !timedOut.get();
      detail = timedOut.get() ? "Arrêté après " + job.timeoutMinutes() + " min." : code == 0 ? "" : "Code de sortie " + code + (code == 137 ? " : mémoire dépassée, ou arrêt forcé." : ".");
    } catch (Server.LostJob e) {
      Main.log("#" + job.id() + " annulé");
      return;
    } catch (InterruptedException e) {
      if (running.get() != null) running.get().kill();
      giveBack(job);
      return;
    } catch (IOException e) {
      detail = "Préparation impossible : " + e.getMessage();
      log.write(detail + "\n");
    } finally {
      if (running.get() != null) running.get().clean();
    }
    report(job, log, success, detail);
  }

  private void giveBack(Job job) {
    try {
      server.release(job);
      Main.log("#" + job.id() + " rendu au serveur");
    } catch (IOException | InterruptedException e) {
      // Sans nouvelles, le serveur le reprendra de lui-même.
    }
  }

  private void report(Job job, LogSender log, boolean success, String detail) {
    try {
      log.close();
      if (log.lost()) {
        Main.log("#" + job.id() + " annulé");
        return;
      }
      for (int attempt = 0; ; attempt++) {
        try {
          server.finish(job, success, detail);
          Main.log("#" + job.id() + (success ? " réussi" : " échoué"));
          return;
        } catch (Server.LostJob e) {
          return;
        } catch (IOException e) {
          if (attempt == 5) throw e;
          Thread.sleep(500L << attempt);
        }
      }
    } catch (IOException e) {
      Main.log("#" + job.id() + " : résultat non transmis, " + e.getMessage());
    } catch (InterruptedException e) {
      // Le résultat n'est pas parti : le serveur refera faire ce travail.
    }
  }
}
