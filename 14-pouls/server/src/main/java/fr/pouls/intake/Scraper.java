package fr.pouls.intake;

import fr.pouls.State.Target;
import fr.pouls.StateFile;
import fr.pouls.store.Labels;
import fr.pouls.store.Samples;
import fr.pouls.store.Store;
import fr.pouls.store.Store.Point;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;

/** Va chercher les mesures des cibles, chacune à son rythme. Une cible lente ne retarde qu'elle-même. */
public final class Scraper implements AutoCloseable {
  private static final int LIMIT = 32 << 20;

  public record Status(boolean up, long at, long millis, int samples, String error) {}

  private final StateFile state;
  private final Store store;
  private final Metadata metadata;
  private final Clock clock;
  private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NORMAL).executor(Executors.newVirtualThreadPerTaskExecutor()).build();
  private final ScheduledExecutorService clockwork = Executors.newSingleThreadScheduledExecutor(r -> Thread.ofPlatform().daemon().name("relevés").unstarted(r));
  private final Map<String, Status> statuses = new ConcurrentHashMap<>();
  private final Map<String, Long> nextAt = new ConcurrentHashMap<>();
  private final Set<String> running = ConcurrentHashMap.newKeySet();
  /** Les séries vues au dernier passage : celles qui manquent au suivant sont déclarées arrêtées. */
  private final Map<String, Set<Labels>> seen = new ConcurrentHashMap<>();

  public Scraper(StateFile state, Store store, Metadata metadata, Clock clock) {
    this.state = state;
    this.store = store;
    this.metadata = metadata;
    this.clock = clock;
  }

  public void start() { clockwork.scheduleWithFixedDelay(this::tick, 200, 200, TimeUnit.MILLISECONDS); }

  private void tick() {
    long now = clock.millis();
    var ids = new HashSet<String>();
    for (var t : state.get().targets()) {
      ids.add(t.id());
      long period = t.seconds() * 1000L;
      // Un décalage propre à chaque cible, pour ne pas toutes les relever à la même seconde.
      long due = nextAt.computeIfAbsent(t.id(), id -> now + Math.floorMod(id.hashCode(), Math.min(period, 3000)));
      if (now < due || !running.add(t.id())) continue;
      nextAt.put(t.id(), Math.max(due + period, now + period / 2));
      Thread.startVirtualThread(() -> { try { scrape(t); } finally { running.remove(t.id()); } });
    }
    for (var id : seen.keySet()) if (!ids.contains(id) && !running.contains(id)) { stop(seen.remove(id), Set.of(), now); statuses.remove(id); nextAt.remove(id); }
  }

  public Status status(String id) { return statuses.get(id); }

  void scrape(Target t) {
    long now = clock.millis(), started = System.nanoTime();
    var uri = URI.create(t.url());
    var labels = new TreeMap<>(t.labels());
    labels.put("job", t.job());
    labels.putIfAbsent("instance", uri.getAuthority());
    var points = new ArrayList<Point>();
    String error = null;
    try {
      var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(Math.min(10, t.seconds()))).header("Accept", "application/openmetrics-text;version=1.0.0;q=0.5,text/plain;version=0.0.4").header("Accept-Encoding", "gzip").header("User-Agent", "Pouls/1.0");
      if (t.bearer() != null && !t.bearer().isEmpty()) request.header("Authorization", "Bearer " + t.bearer());
      var response = http.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
      try (var body = response.body()) {
        if (response.statusCode() != 200) throw new IOException("Réponse " + response.statusCode());
        var in = response.headers().firstValue("Content-Encoding").orElse("").equals("gzip") ? new GZIPInputStream(body) : body;
        var bytes = in.readNBytes(LIMIT + 1);
        if (bytes.length > LIMIT) throw new IOException("Réponse de plus de 32 Mo");
        var content = Exposition.parse(new String(bytes, StandardCharsets.UTF_8), now, response.headers().firstValue("Content-Type").orElse("").startsWith("application/openmetrics-text"), labels);
        points.addAll(content.points());
        metadata.add(content.metas());
      }
    } catch (IOException e) {
      error = e instanceof java.net.http.HttpTimeoutException ? "Pas de réponse à temps" : e instanceof java.net.ConnectException ? "Connexion refusée ou adresse introuvable" : e.getMessage() == null ? e.toString() : e.getMessage();
    } catch (Exposition.Unreadable e) {
      error = e.getMessage();
    } catch (InterruptedException e) {
      return;
    } catch (RuntimeException e) {
      error = e.toString();
    }
    long millis = (System.nanoTime() - started) / 1_000_000;
    int count = points.size();
    var present = new HashSet<Labels>();
    for (var p : points) present.add(p.labels());
    if (seen.containsKey(t.id()) || !present.isEmpty()) stop(seen.put(t.id(), present), present, now);
    own(points, labels, "up", now, error == null ? 1 : 0);
    own(points, labels, "scrape_duration_seconds", now, millis / 1000.0);
    own(points, labels, "scrape_samples_scraped", now, count);
    try {
      store.append(points);
    } catch (RuntimeException e) {
      error = e.getMessage();
    }
    if (state.get().targets().contains(t)) statuses.put(t.id(), new Status(error == null, now, millis, count, error));
  }

  private static void own(ArrayList<Point> points, Map<String, String> labels, String name, long now, double value) {
    var l = new TreeMap<>(labels);
    l.put(Labels.NAME, name);
    points.add(new Point(Labels.of(l), now, value));
  }

  private void stop(Set<Labels> before, Set<Labels> now, long at) {
    if (before == null) return;
    var gone = before.stream().filter(l -> !now.contains(l)).map(l -> new Point(l, at, Samples.STALE)).toList();
    if (!gone.isEmpty()) store.append(gone);
  }

  @Override public void close() { clockwork.shutdownNow(); http.shutdownNow(); }
}
