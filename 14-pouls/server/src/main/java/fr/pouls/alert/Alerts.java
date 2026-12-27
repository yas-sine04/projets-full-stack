package fr.pouls.alert;

import fr.pouls.State;
import fr.pouls.State.Alert;
import fr.pouls.State.Incident;
import fr.pouls.State.Notice;
import fr.pouls.State.Rule;
import fr.pouls.StateFile;
import fr.pouls.query.Engine;
import fr.pouls.query.Expr;
import fr.pouls.query.QueryException;
import fr.pouls.store.Labels;
import fr.pouls.store.Samples;
import fr.pouls.store.Store;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Évalue les règles. Une série qui remplit la condition est d'abord en attente ; elle se déclenche si cela dure. L'état
 * et les messages à envoyer sont enregistrés ensemble : un redémarrage ne remet pas les compteurs à zéro et n'oublie personne.
 */
public final class Alerts {
  private static final Logger LOG = LoggerFactory.getLogger(Alerts.class);
  private static final int HISTORY = 500, PER_RULE = 1000;

  private final StateFile file;
  private final Engine engine;
  private final Store store;
  private final Clock clock;
  private final Map<String, String> errors = new ConcurrentHashMap<>();
  private Map<Labels, Double> traced = Map.of();

  public Alerts(StateFile file, Engine engine, Store store, Clock clock) {
    this.file = file;
    this.engine = engine;
    this.store = store;
    this.clock = clock;
  }

  /** Pourquoi une règle ne peut pas être évaluée, ou null. */
  public String error(String rule) { return errors.get(rule); }

  public synchronized void evaluate() {
    long now = clock.millis();
    var found = new HashMap<String, Map<Map<String, String>, Double>>();
    for (var r : file.get().rules()) {
      try {
        found.put(r.id(), matching(r, now));
        errors.remove(r.id());
      } catch (RuntimeException e) {
        // Sans réponse on ne sait rien : ni déclencher, ni déclarer le problème terminé.
        var message = e instanceof QueryException ? e.getMessage() : "Erreur interne";
        if (!message.equals(errors.put(r.id(), message))) LOG.warn("Règle « {} » : {}", r.name(), message, e instanceof QueryException ? null : e);
      }
    }
    var next = file.update(s -> advance(s, found, now));
    errors.keySet().retainAll(next.rules().stream().map(Rule::id).toList());
    trace(next, now);
  }

  private Map<Map<String, String>, Double> matching(Rule r, long now) {
    var result = engine.instant(r.query(), now);
    if (result.type() != Expr.Type.VECTOR) throw new QueryException("Une règle doit rendre des séries, par exemple une comparaison.");
    if (result.rows().size() > PER_RULE) throw new QueryException("Plus de " + PER_RULE + " séries remplissent la condition : la regrouper.");
    var out = new LinkedHashMap<Map<String, String>, Double>();
    for (var row : result.rows()) out.put(row.labels().withoutName().asMap(), row.values()[0]);
    return out;
  }

  static State advance(State s, Map<String, Map<Map<String, String>, Double>> found, long now) {
    var alerts = new ArrayList<Alert>();
    var incidents = new ArrayList<>(s.incidents());
    var notices = new ArrayList<>(s.notices());
    for (var r : s.rules()) {
      var before = s.alerts().stream().filter(a -> a.rule().equals(r.id())).toList();
      var matching = found.get(r.id());
      if (matching == null) { alerts.addAll(before); continue; }
      var known = new HashMap<Map<String, String>, Alert>();
      for (var a : before) known.put(a.labels(), a);
      List<Incident> started = new ArrayList<>(), ended = new ArrayList<>();
      matching.forEach((labels, value) -> {
        var a = known.remove(labels);
        long since = a == null ? now : a.since();
        boolean firing = a != null && a.firing() || now - since >= r.seconds() * 1000L;
        // La valeur gardée est celle du dernier changement d'état : la réécrire à chaque passage userait le disque pour rien.
        boolean changed = a == null || a.firing() != firing;
        alerts.add(changed ? new Alert(r.id(), labels, since, firing, finite(value)) : a);
        if (firing && (a == null || !a.firing())) {
          var i = new Incident(StateFile.random(9), r.id(), r.name(), r.severity(), message(r, labels, value), labels, now, 0, finite(value));
          incidents.addFirst(i);
          started.add(i);
        }
      });
      for (var a : known.values()) if (a.firing()) end(incidents, i -> i.rule().equals(r.id()) && i.labels().equals(a.labels()), now, ended);
      if (now >= r.mutedUntil()) {
        notify(s, notices, r, "firing", started, now);
        notify(s, notices, r, "resolved", ended, now);
      }
    }
    var ids = s.rules().stream().map(Rule::id).toList();
    end(incidents, i -> !ids.contains(i.rule()), now, new ArrayList<>());
    while (incidents.size() > HISTORY && incidents.getLast().end() != 0) incidents.removeLast();
    return s.withAlerts(List.copyOf(alerts), List.copyOf(incidents), List.copyOf(notices));
  }

  /** JSON n'a ni infini ni NaN. */
  private static double finite(double v) { return Double.isFinite(v) ? v : 0; }

  private static void end(List<Incident> incidents, java.util.function.Predicate<Incident> which, long now, List<Incident> ended) {
    for (int k = 0; k < incidents.size(); k++) {
      var i = incidents.get(k);
      if (i.end() != 0 || !which.test(i)) continue;
      i = new Incident(i.id(), i.rule(), i.name(), i.severity(), i.message(), i.labels(), i.start(), now, i.value());
      incidents.set(k, i);
      ended.add(i);
    }
  }

  private static void notify(State s, List<Notice> notices, Rule r, String status, List<Incident> incidents, long now) {
    if (incidents.isEmpty()) return;
    for (var hook : s.hooks()) {
      var id = StateFile.random(12);
      var body = new LinkedHashMap<String, Object>();
      body.put("id", id);
      body.put("status", status);
      body.put("rule", r.name());
      body.put("severity", r.severity().name().toLowerCase());
      // Le champ que lisent Slack et Mattermost.
      body.put("text", (status.equals("firing") ? "Alerte : " : "Terminé : ") + r.name() + "\n" + String.join("\n", incidents.stream().map(Incident::message).toList()));
      body.put("alerts", incidents.stream().map(i -> {
        var a = new LinkedHashMap<String, Object>();
        a.put("message", i.message());
        a.put("labels", i.labels());
        a.put("value", i.value());
        a.put("startsAt", Instant.ofEpochMilli(i.start()).toString());
        if (i.end() != 0) a.put("endsAt", Instant.ofEpochMilli(i.end()).toString());
        return a;
      }).toList());
      try { notices.add(new Notice(id, hook.id(), StateFile.JSON.writeValueAsString(body), 0, now)); } catch (com.fasterxml.jackson.core.JsonProcessingException e) { throw new IllegalStateException(e); }
    }
  }

  static String message(Rule r, Map<String, String> labels, double value) {
    var text = r.message() == null || r.message().isBlank() ? r.name() + (labels.isEmpty() ? "" : " : " + String.join(", ", labels.values())) : r.message();
    var out = new StringBuilder();
    for (int i = 0; i < text.length(); i++) {
      int end = text.charAt(i) == '{' ? text.indexOf('}', i) : -1;
      if (end < 0) { out.append(text.charAt(i)); continue; }
      var name = text.substring(i + 1, end);
      out.append(name.equals("value") ? number(value) : labels.getOrDefault(name, "?"));
      i = end;
    }
    return out.toString();
  }
  static String number(double v) {
    if (!Double.isFinite(v)) return Double.isNaN(v) ? "inconnu" : "infini";
    double size = Math.abs(v);
    return new java.math.BigDecimal(v).setScale(size >= 100 ? 0 : size >= 1 ? 1 : 3, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString().replace('.', ',');
  }

  /** Les alertes sont aussi des mesures, nommées comme chez Prometheus : on peut les tracer à côté du reste. */
  private void trace(State s, long now) {
    var names = new HashMap<String, Rule>();
    for (var r : s.rules()) names.put(r.id(), r);
    var current = new HashMap<Labels, Double>();
    for (var a : s.alerts()) {
      var l = new TreeMap<>(a.labels());
      l.put(Labels.NAME, "ALERTS");
      l.put("alertname", names.get(a.rule()).name());
      l.put("alertstate", a.firing() ? "firing" : "pending");
      current.put(Labels.of(l), 1.0);
    }
    var points = new ArrayList<Store.Point>();
    current.forEach((l, v) -> points.add(new Store.Point(l, now, v)));
    for (var l : traced.keySet()) if (!current.containsKey(l)) points.add(new Store.Point(l, now, Samples.STALE));
    if (!points.isEmpty()) store.append(points);
    traced = current;
  }
}
