package fr.pouls;

import com.linecorp.armeria.common.HttpHeaderNames;
import com.linecorp.armeria.common.HttpResponse;
import com.linecorp.armeria.common.MediaType;
import com.linecorp.armeria.common.ServerCacheControl;
import com.linecorp.armeria.server.Server;
import com.linecorp.armeria.server.encoding.EncodingService;
import com.linecorp.armeria.server.file.FileService;
import com.linecorp.armeria.server.file.HttpFile;
import fr.pouls.alert.Alerts;
import fr.pouls.alert.Sender;
import fr.pouls.intake.Metadata;
import fr.pouls.intake.Scraper;
import fr.pouls.query.Engine;
import fr.pouls.store.Store;
import fr.pouls.web.Access;
import fr.pouls.web.ConsoleApi;
import fr.pouls.web.MetricsApi;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Assemble le serveur. */
public final class App implements AutoCloseable {
  private static final Logger LOG = LoggerFactory.getLogger(App.class);

  public record Settings(int port, Path data, String password, int retentionDays, boolean trustProxy, boolean demo) {}

  public final StateFile state;
  public final Store store;
  public final Alerts alerts;
  public final Sender sender;
  public final Engine engine;
  private final Scraper scraper;
  private final Server server;
  private final ScheduledExecutorService worker = Executors.newScheduledThreadPool(2, r -> Thread.ofPlatform().daemon().name("veille").unstarted(r));

  public App(Settings settings, Clock clock) throws IOException {
    store = new Store(settings.data.resolve("mesures"), settings.retentionDays * Store.DAY, clock);
    state = new StateFile(settings.data);
    engine = new Engine(store);
    var metadata = new Metadata();
    var access = new Access(state, settings.password, settings.trustProxy, clock);
    var api = new MetricsApi(store, engine, metadata, access, clock);
    scraper = new Scraper(state, store, metadata, clock);
    alerts = new Alerts(state, engine, store, clock);
    sender = new Sender(state, clock);
    var console = new ConsoleApi(state, store, scraper, alerts, sender, access, clock, settings.retentionDays);
    if (settings.demo) {
      var demo = new Demo(store, metadata, clock);
      if (state.fresh()) demo.install(state);
      every(15, demo::live);
    }
    var self = new Self(store, api, metadata, clock);
    every(15, self::measure);
    every(10, alerts::evaluate);
    every(1, sender::send);
    scraper.start();
    var loader = App.class.getClassLoader();
    var index = HttpFile.builder(loader, "public/index.html").cacheControl(ServerCacheControl.REVALIDATED).build().asService();
    server = Server.builder().http(settings.port).maxRequestLength(64 << 20).requestTimeout(Duration.ofSeconds(60)).gracefulShutdownTimeout(Duration.ofMillis(100), Duration.ofSeconds(10))
        .workerGroup(com.linecorp.armeria.common.CommonPools.workerGroup(), false)
        .service("/health", (ctx, req) -> HttpResponse.of("OK"))
        .annotatedService("/api/v1", api)
        .annotatedService("/api", console)
        .serviceUnder("/api/", (ctx, req) -> HttpResponse.of(com.linecorp.armeria.common.HttpStatus.NOT_FOUND, MediaType.JSON_UTF_8, "{\"status\":\"error\",\"errorType\":\"not_found\",\"code\":\"NOT_FOUND\",\"error\":\"Introuvable\",\"message\":\"Introuvable.\"}"))
        .serviceUnder("/assets/", FileService.builder(loader, "public/assets").cacheControl(ServerCacheControl.IMMUTABLE).build())
        // Toute autre adresse est une page de la console : c'est elle qui sait laquelle.
        .serviceUnder("/", FileService.builder(loader, "public").cacheControl(ServerCacheControl.REVALIDATED).build().orElse(index))
        .decorator(EncodingService.builder().minBytesToForceChunkedEncoding(1024).newDecorator())
        .decorator((delegate, ctx, req) -> {
          ctx.mutateAdditionalResponseHeaders(h -> h.add("X-Content-Type-Options", "nosniff").add("Referrer-Policy", "same-origin")
              .add(HttpHeaderNames.CONTENT_SECURITY_POLICY, "default-src 'none'; script-src 'self'; style-src 'self'; font-src 'self'; img-src 'self' data:; connect-src 'self'; form-action 'none'; base-uri 'none'; frame-ancestors 'none'"));
          return delegate.serve(ctx, req);
        }).build();
    server.start().join();
    LOG.info("Pouls écoute sur le port {}", port());
  }

  public int port() { return server.activeLocalPort(); }

  private void every(int seconds, Runnable task) {
    worker.scheduleWithFixedDelay(() -> { try { task.run(); } catch (RuntimeException e) { LOG.error("Tâche régulière interrompue, reprise au prochain passage", e); } }, seconds == 1 ? 1 : 2, seconds, TimeUnit.SECONDS);
  }

  @Override public void close() throws IOException {
    server.stop().join();
    scraper.close();
    worker.shutdown();
    try { worker.awaitTermination(10, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    sender.close();
    store.close();
  }
}
