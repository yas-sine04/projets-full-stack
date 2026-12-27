package fr.roque;

import java.time.Clock;
import org.slf4j.LoggerFactory;

public final class Main {
  private Main() {}

  public static void main(String[] args) {
    var log = LoggerFactory.getLogger(Main.class);
    try {
      var s = App.Settings.from(System.getenv());
      var app = new App(s, Clock.systemUTC());
      Runtime.getRuntime().addShutdownHook(new Thread(app::close));
      log.info("Roque est prêt sur le port {}", s.port());
    } catch (IllegalArgumentException e) {
      log.error("Démarrage impossible : {}", e.getMessage());
      System.exit(1);
    } catch (Exception e) {
      log.error("Démarrage impossible", e);
      System.exit(1);
    }
  }
}
