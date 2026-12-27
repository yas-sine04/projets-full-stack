package fr.pouls;

import fr.pouls.intake.Exposition.Meta;
import fr.pouls.intake.Metadata;
import fr.pouls.store.Labels;
import fr.pouls.store.Store;
import fr.pouls.web.MetricsApi;
import java.lang.management.ManagementFactory;
import java.time.Clock;
import java.util.List;
import java.util.Map;

/** Pouls se mesure aussi lui-même. */
final class Self {
  private static final Map<String, Meta> METAS = Map.of(
      "pouls_series", new Meta("gauge", "Séries en mémoire"), "pouls_mesures_total", new Meta("counter", "Mesures enregistrées"), "pouls_mesures_refusees_total", new Meta("counter", "Mesures refusées"),
      "pouls_disque_octets", new Meta("gauge", "Place occupée"), "pouls_requetes_total", new Meta("counter", "Requêtes de lecture"), "pouls_requetes_secondes_total", new Meta("counter", "Temps passé à y répondre"),
      "pouls_memoire_octets", new Meta("gauge", "Mémoire utilisée par le serveur"));
  private final Store store;
  private final MetricsApi api;
  private final Clock clock;

  Self(Store store, MetricsApi api, Metadata metadata, Clock clock) {
    this.store = store;
    this.api = api;
    this.clock = clock;
    metadata.add(METAS);
  }

  void measure() {
    long now = clock.millis();
    var s = store.stats();
    store.append(List.of(
        point("pouls_series", now, s.series()), point("pouls_mesures_total", now, s.added()), point("pouls_mesures_refusees_total", now, s.refused()),
        point("pouls_disque_octets", now, s.journal(), "partie", "journal"), point("pouls_disque_octets", now, s.blocks(), "partie", "blocs"),
        point("pouls_requetes_total", now, api.queries.sum()), point("pouls_requetes_secondes_total", now, api.queryNanos.sum() / 1e9),
        point("pouls_memoire_octets", now, ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed())));
  }

  private static Store.Point point(String name, long now, double value, String... labels) {
    var l = Labels.of(labels).with(Labels.NAME, name).with("job", "pouls");
    return new Store.Point(l, now, value);
  }
}
