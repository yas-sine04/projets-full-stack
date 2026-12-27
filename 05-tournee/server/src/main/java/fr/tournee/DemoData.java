package fr.tournee;

import fr.tournee.account.Accounts;
import fr.tournee.plan.PlanContent;
import fr.tournee.plan.PlanContent.Place;
import fr.tournee.plan.PlanContent.Stop;
import fr.tournee.plan.PlanContent.Vehicle;
import fr.tournee.plan.Plans;
import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import java.time.LocalDate;
import java.util.List;
import java.util.SplittableRandom;
import java.util.stream.IntStream;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/** Compte et journée d'exemple, créés une seule fois si DEMO_DATA=true. */
@ApplicationScoped
class DemoData {
  private static final String[] SHOPS = {"Boulangerie", "Épicerie", "Librairie", "Café", "Fleuriste", "Pharmacie", "Crèche", "Restaurant"};
  private static final String[] DISTRICTS = {"Croix-Rousse", "Vaise", "Gerland", "Monplaisir", "Part-Dieu", "Villeurbanne", "Bron", "Oullins"};

  void onStart(@Observes StartupEvent event, Accounts accounts, Plans plans, @ConfigProperty(name = "tournee.demo-data") boolean enabled) {
    if (!enabled) return;
    accounts.createIfMissing("demo@demo.test", "demo-tournee-2026").ifPresent(id -> plans.create(id, example()));
  }

  private static PlanContent example() {
    var random = new SplittableRandom(7);
    var stops = IntStream.range(0, 48).mapToObj(i -> {
      int open = List.of(420, 480, 480, 540, 600, 780).get(random.nextInt(6));
      int width = List.of(120, 180, 240, 480).get(random.nextInt(4));
      // Le nom combine deux cycles de même longueur, décalés : 48 noms distincts.
      var name = SHOPS[i % 8] + " " + DISTRICTS[(i + i / 8) % 8];
      return new Stop(name, new Place(round(45.755 + (random.nextDouble() - 0.5) * 0.11), round(4.855 + (random.nextDouble() - 0.5) * 0.14)),
          1 + random.nextInt(6), 5 + 5 * random.nextInt(3), open, Math.min(open + width, 1080));
    }).toList();
    var vehicles = List.of(new Vehicle("Camionnette", 60, 420, 960), new Vehicle("Fourgon", 80, 480, 1020), new Vehicle("Vélo cargo", 25, 480, 840), new Vehicle("Utilitaire", 45, 540, 1080));
    return new PlanContent("Livraisons Lyon", LocalDate.now(), 25, new Place(45.7307, 4.8310), vehicles, stops);
  }

  private static double round(double degrees) {
    return Math.round(degrees * 1e5) / 1e5;
  }
}
