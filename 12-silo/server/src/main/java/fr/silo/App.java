package fr.silo;

import fr.silo.console.Console;
import fr.silo.core.Change.AccessKey;
import fr.silo.core.Refused;
import fr.silo.core.Store;
import fr.silo.core.Unavailable;
import fr.silo.s3.S3;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import org.eclipse.jetty.http.UriCompliance;
import org.eclipse.jetty.server.Handler;
import org.eclipse.jetty.server.HttpConfiguration;
import org.eclipse.jetty.server.HttpConnectionFactory;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Response;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.util.Callback;
import org.eclipse.jetty.util.thread.QueuedThreadPool;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Assemble les pièces et ouvre le port : la console sous « /-/ », S3 partout ailleurs. */
public final class App implements AutoCloseable {
  private static final Logger LOG = LoggerFactory.getLogger(App.class);

  public record Config(int port, List<Path> disks, int parity, long reserve, String rootKey, String rootSecret, String domain) {}

  public final Store store;
  private final Server server;

  public App(Config config) throws Exception {
    // La clé principale vient de la configuration et n'est jamais écrite sur les disques.
    AccessKey root = new AccessKey(config.rootKey, config.rootSecret, "Clé principale", true, Map.of(), 0);
    store = new Store(config.disks, config.parity, config.reserve, 16 << 20);
    Function<String, AccessKey> keys = id -> id.equals(root.id()) ? root : store.catalog.keys.get(id);
    S3 s3 = new S3(store, keys, config.domain);
    Console console = new Console(store, keys, root.id());

    QueuedThreadPool threads = new QueuedThreadPool(256, 16);
    threads.setName("http");
    server = new Server(threads);
    HttpConfiguration http = new HttpConfiguration();
    http.setSendServerVersion(false);
    http.setRequestHeaderSize(16 << 10);
    // Sinon Jetty remplace « text/plain; charset=UTF-8 » par sa propre écriture, et la signature ne correspond plus.
    http.setHeaderCacheCaseSensitive(true);
    http.setHeaderCacheSize(0);
    // Une clé d'objet peut contenir « // », « .. » ou « %2F » : le chemin est lu tel quel, sans jamais désigner un fichier.
    http.setUriCompliance(UriCompliance.UNSAFE);
    ServerConnector connector = new ServerConnector(server, new HttpConnectionFactory(http));
    connector.setPort(config.port);
    connector.setIdleTimeout(60_000);
    server.addConnector(connector);
    server.setStopTimeout(20_000);
    server.setHandler(new Handler.Abstract() {
      @Override
      public boolean handle(Request request, Response response, Callback callback) {
        String id = UUID.randomUUID().toString().substring(0, 18);
        String path = request.getHttpURI().getPath();
        response.getHeaders().put("x-amz-request-id", id);
        try {
          if (path.startsWith("/-/")) console.handle(request, response);
          else if (path.equals("/") && request.getMethod().equals("GET") && request.getHeaders().get("authorization") == null && String.valueOf(request.getHeaders().get("accept")).contains("text/html")) {
            response.setStatus(302);
            response.getHeaders().put("Location", "/-/");
          } else s3.handle(request, response);
          callback.succeeded();
        } catch (Throwable e) {
          fail(request, response, callback, id, e, path);
        }
        return true;
      }
    });
  }

  private static void fail(Request request, Response response, Callback callback, String id, Throwable cause, String path) {
    Refused refused = switch (cause) {
      case Refused r -> r;
      // Le code que les clients d'Amazon comprennent comme « réessayez un peu plus tard ».
      case Unavailable u -> new Refused(503, "SlowDown", u.getMessage());
      default -> new Refused(500, "InternalError", "Erreur inattendue. Référence : " + id);
    };
    if (refused.status == 500 && !(cause instanceof IOException)) LOG.error("{} {} ({})", request.getMethod(), path, id, cause);
    // Trop tard pour prévenir : couper la connexion évite qu'un contenu tronqué passe pour complet.
    if (response.isCommitted()) { callback.failed(cause); return; }
    boolean console = path.startsWith("/-/");
    byte[] body = refused.status == 304 || request.getMethod().equals("HEAD") ? new byte[0] : console ? Console.error(refused) : S3.error(refused, path, id);
    for (String header : List.of("Content-Length", "Content-Range", "ETag", "Last-Modified", "Accept-Ranges")) response.getHeaders().remove(header);
    response.setStatus(refused.status);
    response.getHeaders().put("Content-Type", console ? "application/json" : "application/xml");
    response.getHeaders().put("Content-Length", body.length);
    response.write(true, ByteBuffer.wrap(body), callback);
  }

  public App start() throws Exception {
    server.start();
    LOG.info("Silo écoute sur le port {}", port());
    return this;
  }

  public int port() { return ((ServerConnector) server.getConnectors()[0]).getLocalPort(); }

  @Override
  public void close() throws Exception {
    server.stop();
    store.close();
  }
}
