package fr.carreau;

import fr.carreau.book.Hub;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import org.eclipse.jetty.websocket.api.Callback;
import org.eclipse.jetty.websocket.api.Session;

/**
 * File d'envoi d'une connexion. Un navigateur lent ne retarde ainsi que lui-même : si sa file déborde, il est
 * déconnecté, puis revient chercher l'état complet.
 */
final class SocketClient implements Hub.Client {
  /** Codes lus par le navigateur : 4001 se reconnecter, 4003 ne pas insister. */
  static final int RETRY = 4001;
  static final int GONE = 4003;
  private static final int CAPACITY = 1_000;
  private static final Object END = new Object();

  private final Session session;
  private final BlockingQueue<Object> queue = new ArrayBlockingQueue<>(CAPACITY);
  private volatile int code = RETRY;
  private volatile String reason = "";

  SocketClient(Session session) {
    this.session = session;
    Thread.ofVirtual().name("envoi").start(this::run);
  }

  private void run() {
    try {
      for (var message = queue.take(); message != END; message = queue.take()) {
        var sent = new Callback.Completable();
        session.sendText(Json.write(message), sent);
        sent.get(20, TimeUnit.SECONDS);
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } catch (Exception e) {
      // Connexion perdue ou trop lente : on la ferme ci-dessous.
    }
    session.close(code, reason, Callback.NOOP);
  }

  @Override
  public void send(Object message) {
    if (!queue.offer(message)) stop();
  }

  @Override
  public void close(String why) {
    code = GONE;
    reason = why;
    stop();
  }

  void stop() {
    queue.clear();
    queue.offer(END);
  }
}
