package fr.silo.console;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import fr.silo.core.Caretaker.Pass;
import fr.silo.core.Catalog;
import fr.silo.core.Change.AccessKey;
import fr.silo.core.Change.Rule;
import fr.silo.core.Change.Version;
import fr.silo.core.Change.Versioning;
import fr.silo.core.Disk;
import fr.silo.core.Refused;
import fr.silo.core.Store;
import fr.silo.core.Store.Condition;
import fr.silo.core.Store.Target;
import fr.silo.s3.S3;
import fr.silo.s3.Signature;
import fr.silo.s3.Uri;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import org.eclipse.jetty.http.HttpCookie;
import org.eclipse.jetty.io.Content;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Response;

/**
 * L'interface web et son API. On s'y connecte avec une clé d'accès, dont on garde les droits.
 *
 * <p>Les contenus ne passent pas par ici : la console demande des liens signés, puis parle S3 comme tout le monde.
 */
public final class Console {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String COOKIE = "silo";
  private static final long SESSION = 12 * 3600;
  private static final Map<String, String> TYPES = Map.of("html", "text/html; charset=utf-8", "js", "text/javascript", "css", "text/css", "svg", "image/svg+xml", "woff2", "font/woff2");

  private final Store store;
  private final Function<String, AccessKey> keys;
  private final String rootId;
  private final SecureRandom random = new SecureRandom();

  public Console(Store store, Function<String, AccessKey> keys, String rootId) {
    this.store = store;
    this.keys = keys;
    this.rootId = rootId;
  }

  public void handle(Request request, Response response) throws IOException {
    String path = Uri.decode(request.getHttpURI().getPath(), false).substring(3);
    if (path.equals("health")) { send(response, 200, "application/json", (store.journal.writable() ? "{\"status\":\"UP\"}" : "{\"status\":\"READ_ONLY\"}").getBytes(StandardCharsets.UTF_8)); return; }
    if (path.startsWith("api/")) { api(request, response, path.substring(4).split("/")); return; }
    if (!request.getMethod().equals("GET") && !request.getMethod().equals("HEAD")) throw new Refused(405, "MethodNotAllowed", "Cette page se lit seulement.");
    page(response, path);
  }

  private static void page(Response response, String path) throws IOException {
    // Une adresse de l'interface, sans extension, rend la page : c'est le navigateur qui choisit l'écran.
    String file = path.matches("(assets/)?[A-Za-z0-9_-]+(\\.[A-Za-z0-9_-]+)+") ? path : "index.html";
    try (InputStream in = Console.class.getResourceAsStream("/public/" + file)) {
      if (in == null) throw new Refused(404, "NotFound", "Cette page n'existe pas.");
      response.getHeaders().put("Content-Security-Policy", "default-src 'self'; img-src 'self' data:; style-src 'self' 'unsafe-inline'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'");
      response.getHeaders().put("X-Content-Type-Options", "nosniff");
      response.getHeaders().put("Referrer-Policy", "no-referrer");
      response.getHeaders().put("Cache-Control", file.startsWith("assets/") ? "public, max-age=31536000, immutable" : "no-cache");
      send(response, 200, TYPES.getOrDefault(file.substring(file.lastIndexOf('.') + 1), "application/octet-stream"), in.readAllBytes());
    }
  }

  private static void send(Response response, int status, String type, byte[] body) throws IOException {
    response.setStatus(status);
    response.getHeaders().put("Content-Type", type);
    if (status != 204) response.getHeaders().put("Content-Length", body.length);
    try (OutputStream out = Content.Sink.asOutputStream(response)) { if (body.length > 0) out.write(body); }
  }

  public static byte[] error(Refused e) {
    return JSON.createObjectNode().put("code", e.code).put("message", e.getMessage()).toString().getBytes(StandardCharsets.UTF_8);
  }

  private static JsonNode body(Request request) throws IOException {
    // Un formulaire d'un autre site ne peut pas envoyer ce type sans l'accord du navigateur.
    if (!String.valueOf(request.getHeaders().get("content-type")).startsWith("application/json")) throw Refused.request("Le contenu doit être en JSON.");
    try (InputStream in = Request.asInputStream(request)) {
      byte[] bytes = in.readNBytes(1 << 20);
      JsonNode node = JSON.readTree(bytes);
      if (node == null || !node.isObject()) throw Refused.request("Le contenu est illisible.");
      return node;
    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
      throw Refused.request("Le contenu est illisible.");
    }
  }

  private static String text(JsonNode node, String name) {
    JsonNode v = node.get(name);
    return v == null || !v.isTextual() || v.textValue().isEmpty() ? null : v.textValue();
  }

  private static String required(JsonNode node, String name) {
    String v = text(node, name);
    if (v == null) throw Refused.argument("Il manque « " + name + " ».");
    return v;
  }

  // ---------------------------------------------------------------- session

  private AccessKey signedIn(Request request) {
    for (HttpCookie c : Request.getCookies(request)) {
      if (!c.getName().equals(COOKIE)) continue;
      String[] parts = c.getValue().split("~");
      if (parts.length != 3) continue;
      AccessKey key = keys.apply(parts[0]);
      // Le jeton dépend du secret : supprimer la clé ou changer le secret ferme aussitôt toutes ses sessions.
      if (key != null && MessageDigest.isEqual(token(key, parts[1]).getBytes(StandardCharsets.UTF_8), c.getValue().getBytes(StandardCharsets.UTF_8)) && Long.parseLong(parts[1]) > Instant.now().getEpochSecond()) return key;
    }
    return null;
  }

  private static String token(AccessKey key, String until) {
    return key.id() + "~" + until + "~" + HexFormat.of().formatHex(Signature.hmac(key.secret().getBytes(StandardCharsets.UTF_8), "console " + until));
  }

  private static void cookie(Request request, Response response, String value, long age) {
    boolean https = request.isSecure() || "https".equalsIgnoreCase(request.getHeaders().get("x-forwarded-proto"));
    response.getHeaders().put("Set-Cookie", COOKIE + "=" + value + "; Path=/-/; Max-Age=" + age + "; HttpOnly; SameSite=Strict" + (https ? "; Secure" : ""));
  }

  private Map<String, Object> me(AccessKey key) { return Map.of("id", key.id(), "name", key.name(), "admin", key.admin()); }

  // ---------------------------------------------------------------- API

  private void api(Request request, Response response, String[] path) throws IOException {
    String route = request.getMethod() + " " + path[0];
    response.getHeaders().put("Cache-Control", "no-store");
    AccessKey me = signedIn(request);
    Object answer = switch (route) {
      case "GET session" -> me == null ? Map.of() : me(me);
      case "POST session" -> {
        JsonNode in = body(request);
        AccessKey key = keys.apply(required(in, "key"));
        if (key == null || !MessageDigest.isEqual(key.secret().getBytes(StandardCharsets.UTF_8), required(in, "secret").getBytes(StandardCharsets.UTF_8))) {
          // Les secrets sont longs ; cette pause suffit à décourager les essais en série.
          try { Thread.sleep(400); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
          throw new Refused(400, "BadCredentials", "Clé ou secret incorrect.");
        }
        cookie(request, response, token(key, String.valueOf(Instant.now().getEpochSecond() + SESSION)), SESSION);
        yield me(key);
      }
      case "DELETE session" -> { cookie(request, response, "", 0); yield null; }
      default -> {
        if (me == null) throw new Refused(401, "SignedOut", "Connectez-vous pour continuer.");
        yield api(request, me, route, path);
      }
    };
    if (answer == null) response.setStatus(204);
    else send(response, 200, "application/json", JSON.writeValueAsBytes(answer));
  }

  private static void admin(AccessKey me) { if (!me.admin()) throw new Refused(403, "AccessDenied", "Seule une clé d'administration le permet."); }

  private Object api(Request request, AccessKey me, String route, String[] path) throws IOException {
    Map<String, String> query = new TreeMap<>();
    for (var f : Request.extractQueryParameters(request)) query.put(f.getName(), f.getValue());
    String arg = path.length > 1 ? path[1] : null;
    switch (route) {
      case "GET buckets" -> { return store.catalog.buckets.values().stream().filter(b -> me.admin() || me.grants().containsKey(b.name)).map(b -> bucket(b, me)).toList(); }
      case "POST buckets" -> { admin(me); store.createBucket(required(body(request), "name")); return null; }
      case "PUT buckets" -> { admin(me); configure(arg, body(request)); return null; }
      case "DELETE buckets" -> { admin(me); store.deleteBucket(arg); return null; }
      case "GET objects" -> { return objects(me, query); }
      case "GET object" -> { return object(me, query.getOrDefault("bucket", ""), query.getOrDefault("key", "")); }
      case "POST link" -> { return link(request, me, body(request)); }
      case "POST delete" -> {
        JsonNode in = body(request);
        S3.allow(me, required(in, "bucket"), true);
        store.delete(required(in, "bucket"), List.of(new Target(required(in, "key"), text(in, "version"))));
        return null;
      }
      case "POST restore" -> {
        JsonNode in = body(request);
        String bucket = required(in, "bucket"), key = required(in, "key");
        S3.allow(me, bucket, true);
        store.copy(bucket, key, store.find(bucket, key, required(in, "version")), bucket, key, null, null, Condition.NONE);
        return null;
      }
      case "GET cluster" -> { admin(me); return cluster(); }
      case "POST check" -> { admin(me); store.caretaker.askPass(true); return null; }
      case "POST disks" -> { admin(me); store.caretaker.adopt(slot(arg)); return null; }
      case "GET keys" -> { admin(me); return store.catalog.keys.values().stream().sorted(java.util.Comparator.comparing(AccessKey::created)).map(k -> Map.of("id", k.id(), "name", k.name(), "admin", k.admin(), "grants", k.grants(), "created", k.created())).toList(); }
      case "POST keys" -> { admin(me); return createKey(body(request)); }
      case "PUT keys" -> { admin(me); return changeKey(arg, body(request)); }
      case "DELETE keys" -> { admin(me); if (me.id().equals(arg)) throw Refused.request("Vous utilisez cette clé."); store.deleteKey(String.valueOf(arg)); return null; }
      default -> throw new Refused(404, "NotFound", "Cette adresse n'existe pas.");
    }
  }

  private int slot(String text) {
    if (text == null || !text.matches("\\d{1,3}") || Integer.parseInt(text) >= store.layout.disks.size()) throw new Refused(404, "NotFound", "Ce disque n'existe pas.");
    return Integer.parseInt(text);
  }

  private static Map<String, Object> bucket(Catalog.Bucket b, AccessKey me) {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("name", b.name);
    out.put("created", b.created);
    out.put("versioning", b.versioning);
    out.put("rules", b.rules);
    out.put("objects", b.count.get());
    out.put("bytes", b.bytes.get());
    out.put("uploads", b.uploads.size());
    out.put("write", me.admin() || "write".equals(me.grants().get(b.name)));
    return out;
  }

  private void configure(String name, JsonNode in) {
    Versioning versioning = null;
    if (text(in, "versioning") != null) {
      versioning = switch (text(in, "versioning")) { case "ENABLED" -> Versioning.ENABLED; case "SUSPENDED" -> Versioning.SUSPENDED; default -> throw Refused.argument("Réglage inconnu."); };
    }
    List<Rule> rules = null;
    if (in.has("rules")) {
      rules = new ArrayList<>();
      for (JsonNode r : in.get("rules")) {
        Rule rule = new Rule("regle-" + (rules.size() + 1), r.path("prefix").asText(""), true, days(r, "days"), days(r, "oldVersionDays"), days(r, "uploadDays"), false);
        if (rule.days() + rule.oldVersionDays() + rule.uploadDays() == 0) throw Refused.argument("Une règle doit prévoir au moins une action.");
        rules.add(rule);
      }
    }
    store.configure(String.valueOf(name), versioning, rules);
  }

  private static int days(JsonNode rule, String name) {
    JsonNode v = rule.path(name);
    if (v.isMissingNode() || v.isNull()) return 0;
    if (!v.isInt() || v.intValue() < 0 || v.intValue() > 36_500) throw Refused.argument("Un nombre de jours va de 1 à 36500.");
    return v.intValue();
  }

  private Object objects(AccessKey me, Map<String, String> query) {
    String bucket = query.getOrDefault("bucket", ""), prefix = query.getOrDefault("prefix", ""), after = query.get("after");
    S3.allow(me, bucket, false);
    boolean deleted = "true".equals(query.get("deleted"));
    Store.Page page = store.list(bucket, prefix, "/", after, null, 200, false);
    List<Map<String, Object>> entries = new ArrayList<>();
    for (Store.Entry e : page.entries()) entries.add(e.version() == null ? Map.of("key", e.key()) : version(e.key(), e.version()));
    if (deleted) {
      // Objets supprimés dont l'historique reste : visibles pour pouvoir les remettre.
      Store.Page all = store.list(bucket, prefix, "/", null, null, 1000, true);
      for (Store.Entry e : all.entries()) if (e.version() != null && e.version().marker() && e.latest()) entries.add(version(e.key(), e.version()));
    }
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("entries", entries);
    out.put("next", page.next());
    return out;
  }

  private static Map<String, Object> version(String key, Version v) {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("key", key);
    out.put("id", v.id());
    out.put("time", v.time());
    out.put("size", v.size());
    out.put("etag", v.etag());
    out.put("deleted", v.marker());
    out.put("type", v.headers().get("content-type"));
    return out;
  }

  private Object object(AccessKey me, String bucket, String key) {
    S3.allow(me, bucket, false);
    Version latest = store.find(bucket, key, null);
    Map<String, Object> out = version(key, latest);
    Map<String, String> meta = new TreeMap<>(latest.headers());
    meta.remove("content-type");
    out.put("headers", meta);
    out.put("tags", latest.tags());
    out.put("checksum", latest.checksum());
    out.put("versions", store.bucket(bucket).objects.getOrDefault(key, List.of()).stream().map(v -> version(key, v)).toList());
    return out;
  }

  private Object link(Request request, AccessKey me, JsonNode in) {
    String bucket = required(in, "bucket"), key = required(in, "key"), version = text(in, "version");
    boolean write = "PUT".equals(text(in, "method"));
    S3.allow(me, bucket, write);
    store.bucket(bucket);
    long seconds = in.path("seconds").asLong(900);
    if (seconds < 1 || seconds > 604_800) throw Refused.argument("Un lien vaut sept jours au plus.");
    Map<String, String> extra = new TreeMap<>();
    if (version != null) extra.put("versionId", version);
    if (in.path("download").asBoolean()) extra.put("response-content-disposition", "attachment; filename*=UTF-8''" + Uri.encode(key.substring(key.lastIndexOf('/') + 1), false));
    return Map.of("url", Signature.link(me, write ? "PUT" : "GET", request.getHeaders().get("host"), "/" + bucket + "/" + key, extra, seconds, Instant.now()));
  }

  private Object cluster() {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("data", store.layout.code.data);
    out.put("parity", store.layout.code.parity);
    out.put("writable", store.journal.writable());
    List<Map<String, Object>> disks = new ArrayList<>();
    for (Disk d : store.layout.disks) {
      Map<String, Object> disk = new LinkedHashMap<>();
      disk.put("slot", d.slot);
      disk.put("path", d.root.toString());
      disk.put("state", d.state() == Disk.State.ONLINE && !d.complete() ? "FILLING" : d.state().name());
      disk.put("reason", d.reason());
      disk.put("corrupted", d.corrupted());
      disk.put("repaired", d.repaired());
      if (d.online()) { disk.put("total", d.root.toFile().getTotalSpace()); disk.put("free", d.root.toFile().getUsableSpace()); }
      disks.add(disk);
    }
    out.put("disks", disks);
    Pass pass = store.caretaker.pass();
    out.put("pass", pass);
    out.put("lastCheck", store.caretaker.lastDeep());
    out.put("lost", store.caretaker.lostObjects());
    out.put("contents", store.catalog.blobCount());
    return out;
  }

  // ---------------------------------------------------------------- clés

  private Map<String, String> grants(JsonNode in) {
    Map<String, String> grants = new TreeMap<>();
    in.path("grants").fields().forEachRemaining(g -> {
      String right = g.getValue().asText();
      if (!right.equals("read") && !right.equals("write")) throw Refused.argument("Droit inconnu.");
      store.bucket(g.getKey());
      grants.put(g.getKey(), right);
    });
    return grants;
  }

  private static String name(JsonNode in) {
    String name = required(in, "name").trim();
    if (name.isEmpty() || name.length() > 60) throw Refused.argument("Le nom doit compter de 1 à 60 caractères.");
    return name;
  }

  private Object createKey(JsonNode in) {
    byte[] secret = new byte[30], id = new byte[10];
    random.nextBytes(secret);
    random.nextBytes(id);
    AccessKey key = new AccessKey("SILO" + HexFormat.of().withUpperCase().formatHex(id).substring(0, 16), java.util.Base64.getUrlEncoder().encodeToString(secret), name(in), in.path("admin").asBoolean(), grants(in), System.currentTimeMillis());
    if (key.id().equals(rootId)) throw new IllegalStateException();
    store.saveKey(key);
    // Seule fois où le secret est montré.
    return Map.of("id", key.id(), "secret", key.secret());
  }

  private Object changeKey(String id, JsonNode in) {
    AccessKey old = store.catalog.keys.get(String.valueOf(id));
    if (old == null) throw new Refused(404, "NotFound", "Cette clé n'existe pas.");
    store.saveKey(new AccessKey(old.id(), old.secret(), name(in), in.path("admin").asBoolean(), grants(in), old.created()));
    return null;
  }
}
