package fr.pouls;

import fr.pouls.State.Dashboard;
import fr.pouls.State.Look;
import fr.pouls.State.Panel;
import fr.pouls.State.Query;
import fr.pouls.State.Rule;
import fr.pouls.State.Severity;
import fr.pouls.State.Token;
import fr.pouls.State.Variable;
import fr.pouls.intake.Exposition.Meta;
import fr.pouls.intake.Metadata;
import fr.pouls.store.Labels;
import fr.pouls.store.Store;
import fr.pouls.store.Store.Point;
import java.io.IOException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/** Une boutique en ligne imaginaire, sur trois machines, avec deux jours de passé et un incident toutes les six heures. */
final class Demo {
  private static final long STEP = 15_000, PAST = 2 * Store.DAY;
  private static final String[] ROUTES = {"/", "/recherche", "/panier", "/paiement"};
  private static final double[] SHARE = {0.5, 0.28, 0.15, 0.07}, LIMITS = {0.025, 0.05, 0.1, 0.25, 0.5, 1, 2.5, Double.POSITIVE_INFINITY};

  private final Store store;
  private final Clock clock;
  private final Random random = new Random(7);
  private final Map<Labels, Double> counters = new HashMap<>();
  private double emails = 5;

  private long last;

  Demo(Store store, Metadata metadata, Clock clock) {
    this.store = store;
    this.clock = clock;
    metadata.add(Map.of("http_requests_total", new Meta("counter", "Requêtes reçues"), "http_request_duration_seconds", new Meta("histogram", "Durée des requêtes"), "machine_cpu_ratio", new Meta("gauge", "Part du processeur occupée"),
        "machine_memoire_octets", new Meta("gauge", "Mémoire occupée"), "machine_disque_libre_octets", new Meta("gauge", "Place libre sur le disque"), "boutique_commandes_total", new Meta("counter", "Commandes passées"),
        "file_attente_taches", new Meta("gauge", "Tâches en attente")));
  }

  void install(StateFile file) throws IOException {
    long now = clock.millis() / STEP * STEP, tidied = 0;
    var batch = new ArrayList<Point>();
    for (long t = now - PAST; t <= now; t += STEP) {
      batch.addAll(at(t));
      if (batch.size() > 20_000) { store.append(batch); batch.clear(); }
      if (t - tidied > Store.WINDOW) { tidied = t; store.append(batch); batch.clear(); store.tidy(); }
    }
    store.append(batch);
    last = now;
    file.update(s -> s.withDashboards(dashboards()).withRules(rules()).withTokens(List.of(new Token("demo-lecture", "Lecture (démo)", false, "69ccf31e856173c516fcaae1f4c991765580cf7e442a34c2ab2f31c2aa1cb6f6", now))));
  }

  void live() {
    long t = clock.millis() / STEP * STEP;
    if (t > last) store.append(at(last = t));
  }

  private List<Point> at(long t) {
    var out = new ArrayList<Point>();
    double hour = t / 3_600_000.0 % 24, day = 0.35 + 0.65 * Math.pow(Math.sin(Math.PI * Math.max(0, Math.min(1, (hour - 4) / 19))), 1.4);
    // Toutes les six heures, la deuxième machine déraille douze minutes.
    boolean incident = t / 60_000 % 360 < 12;
    double paid = 0;
    for (int m = 0; m < 3; m++) {
      var machine = "web-" + (m + 1);
      boolean bad = incident && m == 1;
      double rate = 42 * day * (1 + 0.08 * random.nextGaussian()) * (bad ? 0.7 : 1), total = 0;
      for (int r = 0; r < ROUTES.length; r++) {
        double n = Math.max(0, rate * SHARE[r] * STEP / 1000), failed = Math.floor(n * (bad ? 0.22 : random.nextInt(9) == 0 ? 0.01 : 0)), missing = r == 1 ? Math.floor(n * 0.03) : 0;
        n = Math.round(n);
        count(out, t, n - failed - missing, "http_requests_total", machine, "route", ROUTES[r], "code", "200");
        count(out, t, failed, "http_requests_total", machine, "route", ROUTES[r], "code", "500");
        if (r == 1) count(out, t, missing, "http_requests_total", machine, "route", ROUTES[r], "code", "404");
        total += n;
        if (r == 3) paid += n - failed;
      }
      double typical = (bad ? 0.42 : 0.045 + 0.05 * day) * (1 + 0.1 * random.nextGaussian());
      for (double limit : LIMITS) {
        double share = Double.isInfinite(limit) ? 1 : 1 / (1 + Math.pow(limit / Math.max(0.01, typical), -2.4));
        count(out, t, Math.floor(total * share), "http_request_duration_seconds_bucket", machine, "le", Double.isInfinite(limit) ? "+Inf" : limit == 1 ? "1.0" : Double.toString(limit));
      }
      count(out, t, total * typical * 1.3, "http_request_duration_seconds_sum", machine);
      count(out, t, total, "http_request_duration_seconds_count", machine);
      gauge(out, t, Math.min(0.98, (bad ? 0.55 : 0.06) + 0.5 * day * (0.9 + 0.1 * m) + 0.02 * random.nextGaussian()), "machine_cpu_ratio", machine);
      gauge(out, t, Math.round((2.1 + 0.3 * m + 1.6 * (t % 28_800_000) / 28_800_000.0) * 1e9 / 4096) * 4096.0, "machine_memoire_octets", machine);
      gauge(out, t, Math.round(80e9 - (9e9 + 6e9 * m) * (t % (5 * Store.DAY)) / Store.DAY), "machine_disque_libre_octets", machine);
      gauge(out, t, 1, "up", machine);
    }
    count(out, t, Math.floor(paid * 0.32), "boutique_commandes_total", null, "paiement", "carte");
    count(out, t, Math.floor(paid * 0.12), "boutique_commandes_total", null, "paiement", "virement");
    emails = Math.max(0, emails + 3 * day * random.nextGaussian() + (incident ? 6 : -(emails - 5) * 0.08));
    gauge(out, t, Math.round(emails), "file_attente_taches", null, "file", "e-mails");
    gauge(out, t, Math.round(2 + 2 * day + random.nextDouble()), "file_attente_taches", null, "file", "factures");
    return out;
  }

  private static Labels labels(String name, String machine, String... more) {
    var l = Labels.of(more).with(Labels.NAME, name).with("job", "boutique");
    return machine == null ? l : l.with("instance", machine);
  }
  private void count(List<Point> out, long t, double by, String name, String machine, String... more) {
    var l = labels(name, machine, more);
    out.add(new Point(l, t, counters.merge(l, Math.max(0, by), Double::sum)));
  }
  private static void gauge(List<Point> out, long t, double value, String name, String machine, String... more) { out.add(new Point(labels(name, machine, more), t, value)); }

  private static Panel panel(String title, Look look, String unit, int width, Double limit, String... queries) {
    var q = new ArrayList<Query>();
    for (int i = 0; i < queries.length; i += 2) q.add(new Query(queries[i], queries[i + 1]));
    return new Panel(StateFile.random(6), title, look, List.copyOf(q), unit, width, limit);
  }

  private static List<Dashboard> dashboards() {
    var shop = List.of(
        panel("Requêtes par seconde", Look.STAT, "", 1, null, "sum(rate(http_requests_total{instance=~\"$machine\"}[$interval]))", ""),
        panel("Part d'erreurs", Look.STAT, "percent", 1, 0.02, "sum(rate(http_requests_total{code=\"500\",instance=~\"$machine\"}[$interval])) / sum(rate(http_requests_total{instance=~\"$machine\"}[$interval]))", ""),
        panel("Commandes sur 24 h", Look.STAT, "", 1, null, "sum(increase(boutique_commandes_total[1d]))", ""),
        panel("Trafic par page", Look.STACK, "/s", 2, null, "sum by (route) (rate(http_requests_total{instance=~\"$machine\"}[$interval]))", "{route}"),
        panel("Tâches en attente", Look.BARS, "", 1, null, "file_attente_taches", "{file}"),
        panel("Durée des requêtes", Look.LINES, "s", 2, 0.5, "histogram_quantile(0.5, sum by (le) (rate(http_request_duration_seconds_bucket{instance=~\"$machine\"}[$interval])))", "une sur deux",
            "histogram_quantile(0.95, sum by (le) (rate(http_request_duration_seconds_bucket{instance=~\"$machine\"}[$interval])))", "95 sur cent"),
        panel("Disque libre", Look.BARS, "bytes", 1, null, "machine_disque_libre_octets{instance=~\"$machine\"}", "{instance}"),
        panel("Erreurs par machine", Look.LINES, "percent", 3, 0.05, "sum by (instance) (rate(http_requests_total{code=\"500\",instance=~\"$machine\"}[$interval])) / sum by (instance) (rate(http_requests_total{instance=~\"$machine\"}[$interval]))", "{instance}"),
        panel("Processeur", Look.LINES, "percent", 2, null, "machine_cpu_ratio{instance=~\"$machine\"}", "{instance}"),
        panel("Mémoire", Look.LINES, "bytes", 1, null, "machine_memoire_octets{instance=~\"$machine\"}", "{instance}"));
    var self = List.of(
        panel("Séries suivies", Look.STAT, "", 1, null, "pouls_series", ""),
        panel("Mesures reçues", Look.STAT, "/s", 1, null, "rate(pouls_mesures_total[5m])", ""),
        panel("Place sur le disque", Look.STAT, "bytes", 1, null, "sum(pouls_disque_octets)", ""),
        panel("Durée moyenne d'une requête", Look.LINES, "s", 2, null, "rate(pouls_requetes_secondes_total[$interval]) / rate(pouls_requetes_total[$interval])", "durée"),
        panel("Mémoire du serveur", Look.LINES, "bytes", 1, null, "pouls_memoire_octets", "mémoire"));
    return List.of(new Dashboard("boutique", "Boutique", 1, List.of(new Variable("machine", "instance", "machine_cpu_ratio")), shop), new Dashboard("pouls", "Pouls lui-même", 1, List.of(), self));
  }

  private static List<Rule> rules() {
    return List.of(
        new Rule("erreurs", "Trop d'erreurs", "100 * sum by (instance) (rate(http_requests_total{code=\"500\"}[2m])) / sum by (instance) (rate(http_requests_total[2m])) > 5", 60, Severity.CRITICAL, "{instance} échoue sur {value} % des requêtes", 0),
        new Rule("lenteur", "Pages lentes", "histogram_quantile(0.95, sum by (le) (rate(http_request_duration_seconds_bucket[5m]))) > 0.5", 120, Severity.WARNING, "95 % des pages s'affichent en moins de {value} s", 0),
        new Rule("disque", "Disque bientôt plein", "predict_linear(machine_disque_libre_octets[6h], 2 * 86400) < 0", 600, Severity.WARNING, "Le disque de {instance} sera plein dans moins de deux jours", 0),
        new Rule("muet", "Source muette", "up == 0", 60, Severity.CRITICAL, "{job} ({instance}) ne répond plus", 0));
  }
}
