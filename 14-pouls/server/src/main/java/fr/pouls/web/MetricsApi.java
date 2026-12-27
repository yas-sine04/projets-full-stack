package fr.pouls.web;

import com.fasterxml.jackson.core.JsonGenerator;
import com.linecorp.armeria.common.AggregatedHttpRequest;
import com.linecorp.armeria.common.HttpData;
import com.linecorp.armeria.common.HttpHeaderNames;
import com.linecorp.armeria.common.HttpRequest;
import com.linecorp.armeria.common.HttpResponse;
import com.linecorp.armeria.common.HttpStatus;
import com.linecorp.armeria.common.MediaType;
import com.linecorp.armeria.common.QueryParams;
import com.linecorp.armeria.server.ServiceRequestContext;
import com.linecorp.armeria.server.annotation.Blocking;
import com.linecorp.armeria.server.annotation.Get;
import com.linecorp.armeria.server.annotation.Param;
import com.linecorp.armeria.server.annotation.Post;
import fr.pouls.StateFile;
import fr.pouls.intake.Exposition;
import fr.pouls.intake.Metadata;
import fr.pouls.intake.RemoteWrite;
import fr.pouls.query.Engine;
import fr.pouls.query.Expr;
import fr.pouls.query.Parser;
import fr.pouls.query.QueryException;
import fr.pouls.store.Labels;
import fr.pouls.store.Matcher;
import fr.pouls.store.Store;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.atomic.LongAdder;
import java.util.zip.GZIPInputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** L'API de Prometheus : Grafana et les autres outils s'y branchent sans savoir que ce n'est pas lui. */
@Blocking
public final class MetricsApi {
  private static final Logger LOG = LoggerFactory.getLogger(MetricsApi.class);
  private static final int LIMIT = 64 << 20;

  private final Store store;
  private final Engine engine;
  private final Metadata metadata;
  private final Access access;
  private final Clock clock;
  public final LongAdder queries = new LongAdder(), queryNanos = new LongAdder();

  public MetricsApi(Store store, Engine engine, Metadata metadata, Access access, Clock clock) {
    this.store = store;
    this.engine = engine;
    this.metadata = metadata;
    this.access = access;
    this.clock = clock;
  }

  // Lecture

  private interface Body { void write(JsonGenerator out) throws IOException; }

  private HttpResponse answer(HttpRequest request, java.util.function.Function<QueryParams, Body> action) {
    long started = System.nanoTime();
    try {
      access.requireReader(request);
      var body = request.aggregate().join();
      var params = QueryParams.fromQueryString(ServiceRequestContext.current().query() == null ? "" : ServiceRequestContext.current().query());
      if (body.contentType() != null && body.contentType().is(MediaType.FORM_DATA)) params = params.toBuilder().add(QueryParams.fromQueryString(body.contentUtf8(), 65_536)).build();
      var data = action.apply(params);
      var bytes = new ByteArrayOutputStream();
      try (var out = StateFile.JSON.createGenerator(bytes)) {
        out.writeStartObject();
        out.writeStringField("status", "success");
        out.writeFieldName("data");
        data.write(out);
        out.writeEndObject();
      }
      return HttpResponse.of(HttpStatus.OK, MediaType.JSON_UTF_8, HttpData.wrap(bytes.toByteArray()));
    } catch (QueryException e) {
      return error(400, "bad_data", e.getMessage());
    } catch (Problem e) {
      return error(e.status, "unauthorized", e.getMessage());
    } catch (IOException | RuntimeException | Error e) {
      return broken(request, e);
    } finally {
      queries.increment();
      queryNanos.add(System.nanoTime() - started);
    }
  }

  private static HttpResponse broken(HttpRequest request, Throwable e) {
    Throwable cause = e;
    while (cause instanceof java.util.concurrent.CompletionException && cause.getCause() != null) cause = cause.getCause();
    if (cause instanceof com.linecorp.armeria.common.ContentTooLargeException) return error(413, "bad_data", "Plus de 64 Mo en une fois.");
    LOG.error("{} {}", request.method(), ServiceRequestContext.current().path(), cause);
    return error(500, "internal", "Le serveur a rencontré un problème.");
  }

  private static HttpResponse error(int status, String type, String message) {
    var body = StateFile.JSON.createObjectNode().put("status", "error").put("errorType", type).put("error", message);
    return HttpResponse.of(HttpStatus.valueOf(status), MediaType.JSON_UTF_8, body.toString());
  }

  @Get("/query") @Post("/query")
  public HttpResponse query(HttpRequest request) {
    return answer(request, p -> {
      long time = time(p.get("time"), clock.millis());
      var text = required(p, "query");
      if (Parser.parse(text) instanceof Expr.Select s && s.range() > 0) {
        var raw = engine.raw(s, time);
        return out -> {
          start(out, "matrix");
          for (var e : raw) {
            out.writeStartObject();
            labels(out, "metric", e.getKey());
            out.writeArrayFieldStart("values");
            for (int i = 0; i < e.getValue().size; i++) pair(out, e.getValue().t[i], e.getValue().v[i]);
            out.writeEndArray();
            out.writeEndObject();
          }
          end(out);
        };
      }
      var r = engine.instant(text, time);
      return out -> {
        switch (r.type()) {
          case SCALAR, TEXT -> {
            out.writeStartObject();
            out.writeStringField("resultType", r.type() == Expr.Type.SCALAR ? "scalar" : "string");
            out.writeFieldName("result");
            if (r.type() == Expr.Type.SCALAR) pair(out, time, r.numbers()[0]);
            else { out.writeStartArray(); out.writeRawValue(seconds(time)); out.writeString(r.text()); out.writeEndArray(); }
            out.writeEndObject();
          }
          default -> {
            start(out, "vector");
            for (var row : r.rows()) { out.writeStartObject(); labels(out, "metric", row.labels()); out.writeFieldName("value"); pair(out, time, row.values()[0]); out.writeEndObject(); }
            end(out);
          }
        }
      };
    });
  }

  @Get("/query_range") @Post("/query_range")
  public HttpResponse range(HttpRequest request) {
    return answer(request, p -> {
      var r = engine.range(required(p, "query"), time(required(p, "start"), 0), time(required(p, "end"), 0), step(required(p, "step")));
      return out -> {
        start(out, "matrix");
        if (r.type() == Expr.Type.SCALAR) series(out, Labels.EMPTY, r.times(), r.numbers(), i -> true);
        else for (var row : r.rows().stream().sorted((a, b) -> a.labels().compareTo(b.labels())).toList()) series(out, row.labels(), r.times(), row.values(), row::has);
        end(out);
      };
    });
  }

  private static void series(JsonGenerator out, Labels labels, long[] t, double[] v, java.util.function.IntPredicate has) throws IOException {
    out.writeStartObject();
    labels(out, "metric", labels);
    out.writeArrayFieldStart("values");
    for (int i = 0; i < t.length; i++) if (has.test(i)) pair(out, t[i], v[i]);
    out.writeEndArray();
    out.writeEndObject();
  }

  @Get("/labels") @Post("/labels")
  public HttpResponse labels(HttpRequest request) {
    return answer(request, p -> {
      var names = p.getAll("match[]").isEmpty() ? store.labelNames(from(p), to(p)) : new TreeSet<String>();
      for (var m : p.getAll("match[]")) for (var f : store.find(selector(m), from(p), to(p))) for (int i = 0; i < f.labels().size(); i++) names.add(f.labels().key(i));
      return out -> strings(out, names);
    });
  }

  @Get("/label/{name}/values")
  public HttpResponse values(HttpRequest request, @Param String name) {
    return answer(request, p -> {
      var values = p.getAll("match[]").isEmpty() ? store.labelValues(name, from(p), to(p)) : new TreeSet<String>();
      for (var m : p.getAll("match[]")) for (var f : store.find(selector(m), from(p), to(p))) if (!f.labels().get(name).isEmpty()) values.add(f.labels().get(name));
      return out -> strings(out, values);
    });
  }

  @Get("/series") @Post("/series")
  public HttpResponse series(HttpRequest request) {
    return answer(request, p -> {
      if (p.getAll("match[]").isEmpty()) throw new QueryException("Il manque match[].");
      var all = new TreeSet<Labels>();
      for (var m : p.getAll("match[]")) for (var f : store.find(selector(m), from(p), to(p))) all.add(f.labels());
      return out -> { out.writeStartArray(); for (var l : all) { out.writeStartObject(); for (int i = 0; i < l.size(); i++) out.writeStringField(l.key(i), l.value(i)); out.writeEndObject(); } out.writeEndArray(); };
    });
  }

  @Get("/metadata")
  public HttpResponse metadata(HttpRequest request) {
    return answer(request, p -> out -> {
      out.writeStartObject();
      for (var e : metadata.all().entrySet()) {
        if (p.contains("metric") && !p.get("metric").equals(e.getKey())) continue;
        out.writeArrayFieldStart(e.getKey());
        out.writeStartObject();
        out.writeStringField("type", e.getValue().type());
        out.writeStringField("help", e.getValue().help());
        out.writeStringField("unit", "");
        out.writeEndObject();
        out.writeEndArray();
      }
      out.writeEndObject();
    });
  }

  /** Grafana demande la version pour savoir ce qu'il peut utiliser. */
  @Get("/status/buildinfo")
  public HttpResponse version(HttpRequest request) {
    return answer(request, p -> out -> { out.writeStartObject(); out.writeStringField("version", "3.0.0"); out.writeStringField("application", "Pouls"); out.writeEndObject(); });
  }

  // Écriture

  @Post("/write")
  public HttpResponse write(HttpRequest request) {
    return receive(request, body -> RemoteWrite.read(body.content().array()));
  }

  /** Des mesures au format texte ; chaque paramètre de l'adresse devient une étiquette : ?job=sauvegarde&instance=nas. */
  @Post("/import")
  public HttpResponse importText(HttpRequest request) {
    return receive(request, body -> {
      var extra = new TreeMap<String, String>();
      var query = ServiceRequestContext.current().query();
      if (query != null) QueryParams.fromQueryString(query).forEach((k, v) -> extra.put(k, v));
      for (var k : extra.keySet()) if (!k.matches("[a-zA-Z_][a-zA-Z0-9_]*") || k.equals(Labels.NAME)) throw Problem.invalid("« " + k + " » n'est pas un nom d'étiquette.");
      var content = Exposition.parse(text(body), clock.millis(), body.contentType() != null && body.contentType().subtype().equals("openmetrics-text"), extra);
      metadata.add(content.metas());
      return content.points();
    });
  }

  private static String text(AggregatedHttpRequest body) {
    var bytes = body.content().array();
    if ("gzip".equals(body.headers().get(HttpHeaderNames.CONTENT_ENCODING))) {
      try (var in = new GZIPInputStream(new ByteArrayInputStream(bytes))) {
        bytes = in.readNBytes(LIMIT + 1);
      } catch (IOException e) {
        throw Problem.invalid("Compression gzip illisible.");
      }
      if (bytes.length > LIMIT) throw new Problem(413, "TOO_BIG", "Plus de 64 Mo en une fois.");
    }
    return new String(bytes, StandardCharsets.UTF_8);
  }

  private HttpResponse receive(HttpRequest request, java.util.function.Function<AggregatedHttpRequest, List<Store.Point>> read) {
    try {
      access.requireWriter(request);
      var outcome = store.append(read.apply(request.aggregate().join()));
      if (outcome.old() == 0) return HttpResponse.of(HttpStatus.NO_CONTENT);
      return error(400, "bad_data", outcome.old() + " mesures refusées (trop anciennes, dans le futur, ou antérieures à la dernière de leur série), " + outcome.added() + " enregistrées.");
    } catch (Problem e) {
      return error(e.status, "refused", e.getMessage());
    } catch (Exposition.Unreadable | RemoteWrite.Unreadable e) {
      return error(400, "bad_data", e.getMessage());
    } catch (RuntimeException e) {
      return broken(request, e);
    }
  }

  // Paramètres

  private static String required(QueryParams p, String name) {
    var v = p.get(name);
    if (v == null || v.isBlank()) throw new QueryException("Il manque « " + name + " ».");
    return v;
  }
  private long from(QueryParams p) { return time(p.get("start"), 0); }
  private long to(QueryParams p) { return time(p.get("end"), Long.MAX_VALUE); }

  private static long time(String text, long otherwise) {
    if (text == null || text.isEmpty()) return otherwise;
    try {
      if (text.matches("-?\\d+(\\.\\d+)?([eE][+-]?\\d+)?")) {
        double seconds = Double.parseDouble(text);
        if (Math.abs(seconds) < 1e12) return Math.round(seconds * 1000);
      } else return Instant.parse(text).toEpochMilli();
    } catch (DateTimeParseException | ArithmeticException e) { /* dit plus bas */ }
    throw new QueryException("Heure illisible : " + text + ".");
  }
  private static long step(String text) {
    if (text.matches("\\d{1,9}(\\.\\d+)?")) return Math.round(Double.parseDouble(text) * 1000);
    return Parser.milliseconds(text);
  }
  private static List<Matcher> selector(String text) {
    if (Parser.parse(text) instanceof Expr.Select s && s.range() == 0) return s.matchers();
    throw new QueryException("match[] attend une sélection simple, comme up{job=\"web\"}.");
  }

  // JSON

  private static void start(JsonGenerator out, String type) throws IOException { out.writeStartObject(); out.writeStringField("resultType", type); out.writeArrayFieldStart("result"); }
  private static void end(JsonGenerator out) throws IOException { out.writeEndArray(); out.writeEndObject(); }
  private static void labels(JsonGenerator out, String field, Labels l) throws IOException {
    out.writeObjectFieldStart(field);
    for (int i = 0; i < l.size(); i++) out.writeStringField(l.key(i), l.value(i));
    out.writeEndObject();
  }
  private static void strings(JsonGenerator out, java.util.Collection<String> all) throws IOException { out.writeStartArray(); for (var s : all) out.writeString(s); out.writeEndArray(); }
  private static String seconds(long ms) { return ms % 1000 == 0 ? Long.toString(ms / 1000) : java.math.BigDecimal.valueOf(ms, 3).toPlainString(); }
  private static void pair(JsonGenerator out, long t, double v) throws IOException { out.writeStartArray(); out.writeRawValue(seconds(t)); out.writeString(number(v)); out.writeEndArray(); }
  static String number(double v) {
    if (v == Math.rint(v) && Math.abs(v) < 1e15) return v == 0 && 1 / v < 0 ? "-0" : Long.toString((long) v);
    return Double.isNaN(v) ? "NaN" : v == Double.POSITIVE_INFINITY ? "+Inf" : v == Double.NEGATIVE_INFINITY ? "-Inf" : Double.toString(v);
  }
}
