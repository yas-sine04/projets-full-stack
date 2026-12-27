package fr.roque.play;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.LongConsumer;

/** Qui est connecté, et ce que chacun regarde. */
public final class Hub {
  public static final class Client {
    final Long player;
    final Consumer<String> send;
    final Set<String> topics = ConcurrentHashMap.newKeySet();
    Client(Long player, Consumer<String> send) { this.player = player; this.send = send; }
  }
  private final ObjectMapper json;
  private final Set<Client> clients = ConcurrentHashMap.newKeySet();
  private final Map<Long, Integer> online = new ConcurrentHashMap<>();
  private volatile LongConsumer moved = p -> {};
  public Hub(ObjectMapper json) { this.json = json; }
  /** Prévenu quand quelqu'un arrive (premier onglet) ou s'en va (dernier onglet). */
  void onPresence(LongConsumer listener) { moved = listener; }

  public Client join(Long player, Consumer<String> send) {
    var c = new Client(player, send);
    clients.add(c);
    if (player != null && online.merge(player, 1, Integer::sum) == 1) moved.accept(player);
    return c;
  }
  public void leave(Client c) {
    if (!clients.remove(c) || c.player == null) return;
    if (online.computeIfPresent(c.player, (k, n) -> n == 1 ? null : n - 1) == null) moved.accept(c.player);
  }
  public void watch(Client c, String topic) { if (c.topics.size() < 50) c.topics.add(topic); }
  public void unwatch(Client c, String topic) { c.topics.remove(topic); }
  public boolean online(long player) { return online.containsKey(player); }
  public int count() { return clients.size(); }
  public int watching(String topic) { int n = 0; for (var c : clients) if (c.topics.contains(topic)) n++; return n; }

  public void tell(String topic, String type, Map<String, ?> content) { var text = text(type, content); for (var c : clients) if (c.topics.contains(topic)) c.send.accept(text); }
  public void tell(long player, String type, Map<String, ?> content) { var text = text(type, content); for (var c : clients) if (c.player != null && c.player == player) c.send.accept(text); }
  public void tell(Client c, String type, Map<String, ?> content) { c.send.accept(text(type, content)); }
  private String text(String type, Map<String, ?> content) {
    var m = new LinkedHashMap<String, Object>();
    m.put("type", type);
    m.putAll(content);
    try { return json.writeValueAsString(m); } catch (JsonProcessingException e) { throw new IllegalStateException(e); }
  }
}
