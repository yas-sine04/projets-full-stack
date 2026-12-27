package fr.pouls.query;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import fr.pouls.intake.Exposition;
import fr.pouls.store.Labels;
import fr.pouls.store.Store;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Les mêmes mesures et les mêmes requêtes qu'au vrai Prometheus, dont les réponses ont été enregistrées (voir juge/). */
class PrometheusTest {
  @TempDir Path folder;

  private static byte[] read(String name) throws IOException {
    try (var in = new GZIPInputStream(PrometheusTest.class.getResourceAsStream("/prometheus/" + name))) { return in.readAllBytes(); }
  }

  @Test void answersLikePrometheus() throws IOException {
    var end = Instant.parse("2026-01-01T01:30:00Z");
    try (var store = new Store(folder, Store.DAY, Clock.fixed(end, ZoneOffset.UTC))) {
      var points = new ArrayList<>(Exposition.parse(new String(read("mesures.om.gz"), StandardCharsets.UTF_8), 0, true, Map.of()).points());
      points.sort(Comparator.comparingLong(Store.Point::t));
      assertThat(store.append(points)).isEqualTo(new Store.Outcome(points.size(), 0));
      var engine = new Engine(store);
      var wrong = new ArrayList<String>();
      int compared = 0;
      for (var expected : new ObjectMapper().readTree(read("reponses.json.gz"))) {
        compared++;
        var problem = compare(engine, expected);
        if (problem != null) wrong.add(expected.get("query").asText() + " : " + problem);
      }
      assertThat(wrong).isEmpty();
      assertThat(compared).isGreaterThan(450);
    }
  }

  private static String compare(Engine engine, JsonNode expected) {
    var query = expected.get("query").asText();
    boolean range = expected.has("step"), refused = expected.get("type").isNull();
    Map<Labels, Map<Long, Double>> mine = new LinkedHashMap<>();
    try {
      if (!range && Parser.parse(query) instanceof Expr.Select s && s.range() > 0) {
        for (var e : engine.raw(s, expected.get("time").asLong())) for (int i = 0; i < e.getValue().size; i++) mine.computeIfAbsent(e.getKey(), l -> new TreeMap<>()).put(e.getValue().t[i], e.getValue().v[i]);
      } else {
        var r = range ? engine.range(query, expected.get("start").asLong(), expected.get("end").asLong(), expected.get("step").asLong()) : engine.instant(query, expected.get("time").asLong());
        if (r.type() == Expr.Type.TEXT) return r.text().equals(expected.get("result").get(1).asText()) ? null : "texte différent";
        var rows = r.type() == Expr.Type.SCALAR ? List.of(new Engine.Row(Labels.EMPTY, r.numbers())) : r.rows();
        for (var row : rows) for (int i = 0; i < r.times().length; i++) if (row.has(i)) mine.computeIfAbsent(row.labels(), l -> new TreeMap<>()).put(r.times()[i], row.values()[i]);
      }
    } catch (QueryException e) {
      return refused ? null : "refusée à tort : " + e.getMessage();
    }
    if (refused) return "aurait dû être refusée";
    Map<Labels, Map<Long, Double>> theirs = new LinkedHashMap<>();
    if (expected.get("type").asText().equals("scalar")) theirs.put(Labels.EMPTY, values(List.of(expected.get("result"))));
    else for (var s : expected.get("result")) {
      var labels = new TreeMap<String, String>();
      s.get("metric").properties().forEach(e -> labels.put(e.getKey(), e.getValue().asText()));
      theirs.put(Labels.of(labels), values(s.has("values") ? s.get("values") : List.of(s.get("value"))));
    }
    if (!mine.keySet().equals(theirs.keySet())) return "séries " + mine.keySet() + " au lieu de " + theirs.keySet();
    if (!range && query.matches("(sort|topk\\(|bottomk\\().*") && !List.copyOf(mine.keySet()).equals(List.copyOf(theirs.keySet()))) return "ordre différent";
    for (var labels : mine.keySet()) {
      var a = mine.get(labels);
      var b = theirs.get(labels);
      if (!a.keySet().equals(b.keySet())) return "instants différents pour " + labels;
      for (var t : a.keySet()) if (!same(a.get(t), b.get(t))) return labels + " à " + t + " : " + a.get(t) + " au lieu de " + b.get(t);
    }
    return null;
  }

  private static Map<Long, Double> values(Iterable<JsonNode> pairs) {
    var out = new TreeMap<Long, Double>();
    for (var p : pairs) out.put(Math.round(p.get(0).asDouble() * 1000), Engine.number(p.get(1).asText()));
    return out;
  }
  private static boolean same(double a, double b) {
    return Double.isNaN(a) ? Double.isNaN(b) : a == b || Math.abs(a - b) <= 1e-9 * Math.max(1e-3, Math.max(Math.abs(a), Math.abs(b)));
  }
}
