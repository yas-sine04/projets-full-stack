package fr.quai.web;

import io.vertx.core.Vertx;
import io.vertx.core.http.HttpServerResponse;
import io.vertx.ext.web.RoutingContext;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Prévient les navigateurs ouverts qu'il y a du nouveau (Server-Sent Events). À eux de relire ce qu'ils affichent. */
public final class LiveUpdates {
  private static final int MOST = 5_000;
  private final Set<HttpServerResponse> open = ConcurrentHashMap.newKeySet();

  public LiveUpdates(Vertx vertx) {
    // Un signe de vie régulier, pour que les proxys gardent la connexion et que les morts soient repérés.
    vertx.setPeriodic(20_000, t -> send(": ici\n\n"));
  }

  void open(RoutingContext ctx) {
    var response = ctx.response();
    if (open.size() >= MOST) {
      response.setStatusCode(503).end();
      return;
    }
    response.setChunked(true).putHeader("Content-Type", "text/event-stream; charset=utf-8").putHeader("Content-Encoding", "identity").putHeader("X-Accel-Buffering", "no");
    response.exceptionHandler(e -> open.remove(response));
    response.closeHandler(v -> open.remove(response));
    open.add(response);
    response.write("retry: 2000\nevent: ready\ndata: 1\n\n");
  }

  public void announce() {
    send("event: change\ndata: 1\n\n");
  }

  private void send(String text) {
    for (var response : open) {
      // Un navigateur qui ne lit plus rien ne doit pas remplir la mémoire.
      if (response.closed() || response.writeQueueFull()) {
        open.remove(response);
        if (!response.closed()) response.reset();
      } else response.write(text);
    }
  }
}
