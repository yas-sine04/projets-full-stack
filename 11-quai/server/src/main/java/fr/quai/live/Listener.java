package fr.quai.live;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import org.postgresql.PGConnection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Attend les annonces de PostgreSQL : un changement fait sur un serveur arrive aussitôt sur les autres. */
public final class Listener implements AutoCloseable {
  private static final Logger LOG = LoggerFactory.getLogger(Listener.class);
  private final String url;
  private final String user;
  private final String password;
  private final Network network;
  private final Thread thread;
  private volatile boolean stopped;

  public Listener(String url, String user, String password, Network network) {
    this.url = url;
    this.user = user;
    this.password = password;
    this.network = network;
    thread = Thread.ofPlatform().name("annonces").daemon().start(this::run);
  }

  private void run() {
    while (!stopped) {
      try (var connection = DriverManager.getConnection(url, user, password)) {
        listen(connection);
      } catch (Exception e) {
        if (stopped) return;
        LOG.warn("Écoute de la base interrompue, nouvel essai dans une seconde : {}", e.toString());
        pause();
      }
    }
  }

  private void listen(Connection connection) throws SQLException {
    try (var statement = connection.createStatement()) {
      statement.execute("LISTEN quai");
    }
    // Des annonces ont pu passer pendant la coupure.
    network.refresh();
    var pg = connection.unwrap(PGConnection.class);
    while (!stopped) {
      var notices = pg.getNotifications(20_000);
      if (notices != null && notices.length > 0) network.refresh();
      else if (!connection.isValid(5)) throw new SQLException("connexion perdue");
    }
  }

  private static void pause() {
    try {
      Thread.sleep(1_000);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  @Override
  public void close() {
    stopped = true;
    thread.interrupt();
  }
}
