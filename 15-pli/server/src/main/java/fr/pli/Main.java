package fr.pli;

import fr.pli.trust.DnsClient;
import java.time.Clock;
import org.slf4j.LoggerFactory;

public final class Main {
  private Main() {}

  public static void main(String[] args) {
    var log = LoggerFactory.getLogger(Main.class);
    try {
      var s = Settings.from(System.getenv());
      var app = new App(s, Clock.systemUTC(), new DnsClient(s.dns()), 25);
      Runtime.getRuntime().addShutdownHook(new Thread(app::close));
      log.info("Pli est prêt : webmail sur le port {}, SMTP {}, envoi {} et {}, IMAP {} et {}", app.httpPort(), s.smtpPort(), s.submissionPort(), s.submissionsPort(), s.imapPort(), s.imapsPort());
    } catch (IllegalArgumentException e) {
      log.error("Démarrage impossible : {}", e.getMessage());
      System.exit(1);
    } catch (Exception e) {
      log.error("Démarrage impossible", e);
      System.exit(1);
    }
  }
}
