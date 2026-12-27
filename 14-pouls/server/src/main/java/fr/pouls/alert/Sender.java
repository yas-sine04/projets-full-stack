package fr.pouls.alert;

import fr.pouls.State.Hook;
import fr.pouls.State.Notice;
import fr.pouls.StateFile;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Envoie les messages d'alerte, et insiste : 5 s, 10 s, 20 s… pendant environ une heure et demie. */
public final class Sender implements AutoCloseable {
  private static final Logger LOG = LoggerFactory.getLogger(Sender.class);
  private static final int ATTEMPTS = 11;

  private final StateFile file;
  private final Clock clock;
  private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).executor(Executors.newVirtualThreadPerTaskExecutor()).build();
  private final Set<String> sending = ConcurrentHashMap.newKeySet();
  private final Map<String, String> last = new ConcurrentHashMap<>();

  public Sender(StateFile file, Clock clock) { this.file = file; this.clock = clock; }

  /** Le résultat du dernier envoi à cette adresse, ou null. */
  public String last(String hook) { return last.get(hook); }

  public void send() {
    long now = clock.millis();
    var hooks = file.get().hooks();
    for (var n : file.get().notices()) {
      if (n.nextAt() > now || !sending.add(n.id())) continue;
      var hook = hooks.stream().filter(h -> h.id().equals(n.hook())).findFirst();
      Thread.startVirtualThread(() -> { try { deliver(n, hook.orElse(null)); } finally { sending.remove(n.id()); } });
    }
  }

  private void deliver(Notice n, Hook hook) {
    boolean done = hook == null;
    if (hook != null) {
      var error = post(hook, n.body());
      done = error == null;
      last.put(hook.id(), done ? "" : error);
      if (!done && n.attempts() + 1 >= ATTEMPTS) { LOG.error("Message abandonné après {} essais vers {} : {}", ATTEMPTS, hook.name(), error); done = true; }
    }
    boolean over = done;
    file.update(s -> s.withAlerts(s.alerts(), s.incidents(), s.notices().stream().filter(o -> !over || !o.id().equals(n.id()))
        .map(o -> o.id().equals(n.id()) ? new Notice(o.id(), o.hook(), o.body(), o.attempts() + 1, clock.millis() + (5000L << o.attempts())) : o).toList()));
  }

  /** null si le message est arrivé, sinon pourquoi. */
  public String post(Hook hook, String body) {
    try {
      var request = HttpRequest.newBuilder(URI.create(hook.url())).timeout(Duration.ofSeconds(10)).header("Content-Type", "application/json").header("User-Agent", "Pouls/1.0").POST(HttpRequest.BodyPublishers.ofString(body));
      if (hook.secret() != null && !hook.secret().isEmpty()) request.header("Pouls-Signature", "sha256=" + sign(hook.secret(), body));
      int status = http.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode();
      return status / 100 == 2 ? null : "Réponse " + status;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return "Interrompu";
    } catch (Exception e) {
      return e instanceof java.net.http.HttpTimeoutException ? "Pas de réponse à temps" : "Adresse injoignable";
    }
  }

  static String sign(String secret, String body) {
    try {
      var mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
      return HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
    } catch (java.security.GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  @Override public void close() { http.shutdownNow(); }
}
