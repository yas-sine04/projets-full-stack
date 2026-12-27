package fr.silo.core;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Un disque : un dossier, son état de santé et les fils d'exécution qui lui sont réservés. */
public final class Disk {
  public enum State {
    ONLINE,
    /** Dossier absent, ou erreur de lecture ou d'écriture. Le disque est réessayé régulièrement. */
    FAILED,
    /** Dossier vide à la place d'un disque connu : attend une décision, car ce peut être un montage oublié. */
    BLANK
  }

  private static final Logger LOG = LoggerFactory.getLogger(Disk.class);
  /** Au-delà, le disque est tenu pour bloqué : les autres ne doivent pas l'attendre. */
  private static final int PATIENCE = 15;

  public final int slot;
  public final Path root;
  final Layout.Format format;
  final AtomicLong corrupted = new AtomicLong();
  final AtomicLong repaired = new AtomicLong();
  /** Les morceaux manquants de ce disque sont tous revenus. */
  volatile boolean complete;
  private volatile State state;
  private volatile String reason;
  private final ExecutorService io;

  Disk(int slot, Path root, Layout.Format format, State state, String reason) {
    this.slot = slot;
    this.root = root;
    this.format = format;
    this.state = state;
    this.reason = reason;
    io = Executors.newFixedThreadPool(4, Thread.ofPlatform().daemon().name("disque-" + (slot + 1) + "-", 0).factory());
  }

  public State state() { return state; }
  public String reason() { return reason; }
  public boolean complete() { return complete; }
  public long corrupted() { return corrupted.get(); }
  public long repaired() { return repaired.get(); }
  public boolean online() { return state == State.ONLINE; }

  Path blob(String id) { return root.resolve("data").resolve(id.substring(0, 2)).resolve(id); }
  Path meta() { return root.resolve("meta"); }

  <T> Future<T> submit(Callable<T> work) { return io.submit(work); }

  /** Résultat du travail, ou une IOException s'il échoue ou s'éternise. */
  static <T> T await(Future<T> work) throws IOException {
    try {
      return work.get(PATIENCE, TimeUnit.SECONDS);
    } catch (ExecutionException e) {
      throw e.getCause() instanceof IOException io ? io : new IOException(e.getCause());
    } catch (TimeoutException e) {
      throw new IOException("Le disque ne répond plus");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrompu");
    }
  }

  synchronized void failed(Throwable cause) {
    complete = false;
    if (state != State.ONLINE) return;
    state = State.FAILED;
    reason = String.valueOf(cause.getMessage() == null ? cause : cause.getMessage());
    LOG.warn("Disque {} ({}) mis de côté : {}", slot + 1, root, reason);
  }

  /** Relit l'identité du disque et y écrit : assez pour le remettre en service. */
  boolean probe() {
    try {
      return await(submit(() -> {
        if (!Files.isDirectory(root)) { note(State.FAILED, "Dossier absent"); return false; }
        Layout.Format found = Layout.read(root);
        if (found == null) {
          boolean empty = Layout.empty(root);
          note(empty ? State.BLANK : State.FAILED, empty ? "Disque vide" : "Ce dossier n'est pas un disque de Silo");
          return false;
        }
        if (!found.equals(format)) { note(State.FAILED, "Ce disque appartient à un autre emplacement"); return false; }
        Path trial = root.resolve("essai.tmp");
        writeDurably(trial, new byte[4096]);
        Files.delete(trial);
        return true;
      }));
    } catch (IOException e) {
      note(State.FAILED, String.valueOf(e.getMessage()));
      return false;
    }
  }

  private synchronized void note(State state, String reason) {
    if (this.state == State.ONLINE) return;
    this.state = state;
    this.reason = reason;
  }

  synchronized void restored() {
    if (state == State.ONLINE) return;
    state = State.ONLINE;
    reason = null;
    LOG.info("Disque {} ({}) de nouveau en service", slot + 1, root);
  }

  /** Un fichier introuvable vient-il du fichier, ou du disque entier ? */
  boolean stillThere() {
    return Files.exists(root.resolve(Layout.FILE));
  }

  static void writeDurably(Path file, byte[] content) throws IOException {
    try (FileChannel channel = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
      writeFully(channel, java.nio.ByteBuffer.wrap(content), 0);
      channel.force(true);
    }
    syncDirectory(file.getParent());
  }

  static void writeFully(FileChannel channel, java.nio.ByteBuffer buffer, long at) throws IOException {
    while (buffer.hasRemaining()) at += channel.write(buffer, at);
  }

  /** Sans cela, un nom de fichier tout neuf peut disparaître dans une coupure de courant. */
  static void syncDirectory(Path directory) throws IOException {
    try (FileChannel channel = FileChannel.open(directory, StandardOpenOption.READ)) {
      channel.force(true);
    }
  }

  void close() { io.shutdownNow(); }
}
