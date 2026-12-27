package fr.quai;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import fr.quai.core.Db;
import fr.quai.live.Listener;
import fr.quai.live.Network;
import fr.quai.store.Accounts;
import fr.quai.store.Disruptions;
import fr.quai.store.Feeds;
import fr.quai.web.Api;
import fr.quai.web.LiveUpdates;
import io.vertx.core.Vertx;
import io.vertx.core.http.HttpServer;
import io.vertx.core.http.HttpServerOptions;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;

/** Assemble et démarre l'application. */
public final class App implements AutoCloseable {
  public record Config(int port, String url, String user, String password, int iterations, int attempts, boolean trustProxy, boolean demo, String adminEmail, String adminPassword) {}

  private final HikariDataSource source;
  private final Vertx vertx = Vertx.vertx();
  private final ExecutorService threads = Executors.newVirtualThreadPerTaskExecutor();
  private final Listener listener;
  private final HttpServer server;

  public App(Config config) throws Exception {
    var hikari = new HikariConfig();
    hikari.setJdbcUrl(config.url);
    hikari.setUsername(config.user);
    hikari.setPassword(config.password);
    hikari.setAutoCommit(false);
    hikari.setMaximumPoolSize(10);
    source = new HikariDataSource(hikari);
    Flyway.configure().dataSource(source).load().migrate();
    var db = new Db(source);
    var accounts = new Accounts(db, config.iterations);
    var feeds = new Feeds(db);
    var disruptions = new Disruptions(db);
    if (!config.adminEmail.isEmpty()) accounts.create(config.adminEmail, "Administration", config.adminPassword);
    if (config.demo) Demo.install(accounts, feeds, disruptions);
    var live = new LiveUpdates(vertx);
    var network = new Network(feeds, disruptions, live::announce);
    network.refresh();
    listener = new Listener(config.url, config.user, config.password, network);
    var api = new Api(vertx, threads, accounts, feeds, disruptions, network, live, config.attempts, config.trustProxy);
    server = vertx.createHttpServer(new HttpServerOptions().setPort(config.port).setCompressionSupported(true).setIdleTimeout(120).setIdleTimeoutUnit(TimeUnit.SECONDS)).requestHandler(api.router())
        .listen().toCompletionStage().toCompletableFuture().get(30, TimeUnit.SECONDS);
  }

  public int port() {
    return server.actualPort();
  }

  @Override
  public void close() {
    listener.close();
    vertx.close().toCompletionStage().toCompletableFuture().join();
    threads.close();
    source.close();
  }
}
