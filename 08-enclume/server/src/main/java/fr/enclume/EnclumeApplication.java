package fr.enclume;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class EnclumeApplication {
  public static void main(String[] args) {
    // Sinon, une branche ou un fichier au nom accentué ne pourrait pas être écrit sur le disque.
    if (!"UTF-8".equals(System.getProperty("sun.jnu.encoding"))) {
      System.err.println("Lancez ce programme avec LC_ALL=C.UTF-8.");
      System.exit(1);
    }
    SpringApplication.run(EnclumeApplication.class, args);
  }
}
