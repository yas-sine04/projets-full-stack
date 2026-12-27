package fr.silo.s3;

import fr.silo.core.Catalog;
import fr.silo.core.Change.AccessKey;
import fr.silo.core.Change.Checksum;
import fr.silo.core.Change.Part;
import fr.silo.core.Change.Rule;
import fr.silo.core.Change.Version;
import fr.silo.core.Change.Versioning;
import fr.silo.core.Refused;
import fr.silo.core.Store;
import fr.silo.core.Store.About;
import fr.silo.core.Store.Chosen;
import fr.silo.core.Store.Condition;
import fr.silo.core.Store.Target;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import org.eclipse.jetty.http.HttpField;
import org.eclipse.jetty.io.Content;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Response;
import org.w3c.dom.Element;

/** Les opérations de S3, telles que les clients d'Amazon les appellent. */
public final class S3 {
  private static final DateTimeFormatter HTTP_DATE = DateTimeFormatter.ofPattern("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).withZone(ZoneOffset.UTC);
  private static final DateTimeFormatter ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);
  /** En-têtes gardés avec l'objet et rendus avec lui. */
  private static final List<String> KEPT = List.of("content-type", "cache-control", "content-disposition", "content-encoding", "content-language", "expires");
  private static final int XML_LIMIT = 4 << 20;

  private final Store store;
  /** Avec un domaine, « compartiment.domaine » vaut « domaine/compartiment ». */
  private final String domain;
  private final java.util.function.Function<String, AccessKey> keys;

  public S3(Store store, java.util.function.Function<String, AccessKey> keys, String domain) {
    this.store = store;
    this.keys = keys;
    this.domain = domain;
  }

  private final class Exchange {
    final Request request;
    final Response response;
    final String method;
    final Map<String, String> query;
    final String bucket;
    final String key;
    final Signature.Verified auth;

    Exchange(Request request, Response response) {
      this.request = request;
      this.response = response;
      method = request.getMethod();
      query = Uri.query(request.getHttpURI().getQuery());
      String path = Uri.decode(request.getHttpURI().getPath(), false);
      auth = Signature.verify(new Signature.Call(method, path, query, this::header), keys, Instant.now());
      String host = header("host") == null ? "" : header("host").replaceFirst(":\\d+$", "");
      String rest = path.substring(1);
      if (domain != null && host.endsWith("." + domain)) {
        bucket = host.substring(0, host.length() - domain.length() - 1);
        key = rest;
      } else {
        int cut = rest.indexOf('/');
        bucket = cut < 0 ? rest : rest.substring(0, cut);
        key = cut < 0 ? "" : rest.substring(cut + 1);
      }
      if (key.getBytes(StandardCharsets.UTF_8).length > 1024) throw new Refused(400, "KeyTooLongError", "Une clé ne peut pas dépasser 1024 octets.");
    }

    String header(String name) {
      List<String> values = request.getHeaders().getValuesList(name);
      return values.isEmpty() ? null : String.join(",", values.stream().map(String::trim).toList());
    }

    boolean has(String name) { return query.containsKey(name); }
    String version() { String v = query.get("versionId"); return v == null || v.isEmpty() ? null : v; }
    void set(String name, Object value) { if (value != null) response.getHeaders().put(name, value.toString()); }

    void need(boolean write) { allow(auth.key(), bucket, write); }
    void admin() { if (!auth.key().admin()) throw Signature.denied("Cette clé n'a pas ce droit."); }

    void xml(Xml xml) throws IOException { send(200, "application/xml", xml.bytes()); }

    void send(int status, String type, byte[] body) throws IOException {
      response.setStatus(status);
      if (type != null) set("Content-Type", type);
      if (status != 204) set("Content-Length", body.length);
      try (OutputStream out = Content.Sink.asOutputStream(response)) { if (!method.equals("HEAD") && body.length > 0) out.write(body); }
    }

    void done(int status) throws IOException { send(status, null, new byte[0]); }

    Element readXml(String root) throws IOException {
      Body body = new Body(Request.asInputStream(request), auth, this::header, null);
      if (body.length() > XML_LIMIT) throw Xml.malformed();
      return Xml.parse(body.readAllBytes(), root);
    }
  }

  /** « read » permet de lire et de lister, « write » aussi d'écrire et de supprimer. */
  public static void allow(AccessKey key, String bucket, boolean write) {
    if (key.admin()) return;
    String grant = key.grants().get(bucket);
    if (grant == null || write && !grant.equals("write")) throw Signature.denied("Cette clé n'a pas ce droit sur ce compartiment.");
  }

  public void handle(Request request, Response response) throws IOException {
    Exchange x = new Exchange(request, response);
    if (x.bucket.isEmpty()) {
      if (!x.method.equals("GET") || !x.key.isEmpty()) throw notAllowed();
      listBuckets(x);
    } else if (x.key.isEmpty()) bucket(x);
    else object(x);
  }

  private static Refused notAllowed() { return new Refused(405, "MethodNotAllowed", "Cette opération n'existe pas ici."); }
  private static Refused notSupported(String what) { return new Refused(501, "NotImplemented", "Silo ne prend pas en charge : " + what + "."); }

  // ---------------------------------------------------------------- compartiments

  private void listBuckets(Exchange x) throws IOException {
    Xml xml = Xml.root("ListAllMyBucketsResult").open("Owner").put("ID", "silo").put("DisplayName", "silo").close().open("Buckets");
    for (Catalog.Bucket b : store.catalog.buckets.values()) {
      if (x.auth.key().admin() || x.auth.key().grants().containsKey(b.name)) xml.open("Bucket").put("Name", b.name).put("CreationDate", iso(b.created)).close();
    }
    x.xml(xml);
  }

  /** Questions sur des réglages que Silo n'a pas : la réponse d'Amazon quand rien n'est réglé. */
  private static final Map<String, String[]> UNSET = Map.of(
      "policy", new String[] {"404", "NoSuchBucketPolicy"}, "cors", new String[] {"404", "NoSuchCORSConfiguration"}, "tagging", new String[] {"404", "NoSuchTagSet"},
      "website", new String[] {"404", "NoSuchWebsiteConfiguration"}, "encryption", new String[] {"404", "ServerSideEncryptionConfigurationNotFoundError"},
      "object-lock", new String[] {"404", "ObjectLockConfigurationNotFoundError"}, "replication", new String[] {"404", "ReplicationConfigurationNotFoundError"});

  private void bucket(Exchange x) throws IOException {
    switch (x.method) {
      case "GET", "HEAD" -> {
        x.need(false);
        store.bucket(x.bucket);
        for (var unset : UNSET.entrySet()) if (x.has(unset.getKey())) throw new Refused(Integer.parseInt(unset.getValue()[0]), unset.getValue()[1], "Rien de tel n'est réglé sur ce compartiment.");
        if (x.method.equals("HEAD")) { x.set("x-amz-bucket-region", "us-east-1"); x.done(200); }
        else if (x.has("location")) x.xml(Xml.root("LocationConstraint"));
        else if (x.has("versioning")) x.xml(Xml.root("VersioningConfiguration").put("Status", switch (store.bucket(x.bucket).versioning) { case OFF -> null; case ENABLED -> "Enabled"; case SUSPENDED -> "Suspended"; }));
        else if (x.has("lifecycle")) x.xml(rules(store.bucket(x.bucket).rules));
        else if (x.has("uploads")) listUploads(x);
        else if (x.has("versions")) listVersions(x);
        else if (x.has("acl")) x.xml(acl());
        else if (x.has("requestPayment") || x.has("logging") || x.has("notification") || x.has("accelerate")) throw notSupported("ce réglage");
        else list(x);
      }
      case "PUT" -> {
        x.admin();
        if (x.has("versioning")) {
          String status = Xml.text(x.readXml("VersioningConfiguration"), "Status");
          if (!"Enabled".equals(status) && !"Suspended".equals(status)) throw Xml.malformed();
          store.configure(x.bucket, status.equals("Enabled") ? Versioning.ENABLED : Versioning.SUSPENDED, null);
        } else if (x.has("lifecycle")) store.configure(x.bucket, null, rules(x.readXml("LifecycleConfiguration")));
        else if (!x.query.isEmpty() && x.query.keySet().stream().noneMatch(k -> k.startsWith("X-Amz-") || k.equals("x-id"))) throw notSupported(x.query.keySet().iterator().next());
        else { store.createBucket(x.bucket); x.set("Location", "/" + x.bucket); }
        x.done(200);
      }
      case "DELETE" -> {
        x.admin();
        if (x.has("lifecycle")) store.configure(x.bucket, null, List.of());
        else if (x.has("policy") || x.has("cors") || x.has("tagging")) store.bucket(x.bucket);
        else store.deleteBucket(x.bucket);
        x.done(204);
      }
      case "POST" -> {
        if (!x.has("delete")) throw notSupported("l'envoi par formulaire");
        x.need(true);
        deleteMany(x);
      }
      default -> throw notAllowed();
    }
  }

  private static Xml acl() {
    return Xml.root("AccessControlPolicy").open("Owner").put("ID", "silo").close().open("AccessControlList").open("Grant").open("Grantee").put("ID", "silo").close().put("Permission", "FULL_CONTROL").close().close();
  }

  private static Xml rules(List<Rule> rules) {
    if (rules.isEmpty()) throw new Refused(404, "NoSuchLifecycleConfiguration", "Aucune règle de nettoyage n'est réglée.");
    Xml xml = Xml.root("LifecycleConfiguration");
    for (Rule r : rules) {
      xml.open("Rule").put("ID", r.id()).open("Filter").put("Prefix", r.prefix() == null ? "" : r.prefix()).close().put("Status", r.enabled() ? "Enabled" : "Disabled");
      if (r.days() > 0 || r.loneMarkers()) { xml.open("Expiration"); if (r.days() > 0) xml.put("Days", r.days()); else xml.put("ExpiredObjectDeleteMarker", true); xml.close(); }
      if (r.oldVersionDays() > 0) xml.open("NoncurrentVersionExpiration").put("NoncurrentDays", r.oldVersionDays()).close();
      if (r.uploadDays() > 0) xml.open("AbortIncompleteMultipartUpload").put("DaysAfterInitiation", r.uploadDays()).close();
      xml.close();
    }
    return xml;
  }

  private static List<Rule> rules(Element root) {
    List<Rule> rules = new ArrayList<>();
    for (Element e : Xml.all(root, "Rule")) {
      // Une règle à moitié comprise effacerait trop : ce qui n'est pas pris en charge est refusé.
      for (String unknown : List.of("Transition", "NoncurrentVersionTransition")) if (!Xml.all(e, unknown).isEmpty()) throw notSupported(unknown);
      for (Element f : Xml.all(e, "Filter")) for (String unknown : List.of("Tag", "And", "ObjectSizeGreaterThan", "ObjectSizeLessThan")) if (!Xml.all(f, unknown).isEmpty()) throw notSupported("le filtre " + unknown);
      if (Xml.text(e, "Expiration", "Date") != null) throw notSupported("l'expiration à une date fixe");
      if (Xml.text(e, "NoncurrentVersionExpiration", "NewerNoncurrentVersions") != null) throw notSupported("NewerNoncurrentVersions");
      String id = Xml.text(e, "ID"), prefix = Xml.text(e, "Filter", "Prefix"), old = Xml.text(e, "Prefix"), status = Xml.text(e, "Status");
      if (!"Enabled".equals(status) && !"Disabled".equals(status)) throw Xml.malformed();
      Rule rule = new Rule(id == null || id.isBlank() ? "regle-" + (rules.size() + 1) : id, prefix != null ? prefix : old == null ? "" : old, status.equals("Enabled"),
          days(Xml.text(e, "Expiration", "Days")), days(Xml.text(e, "NoncurrentVersionExpiration", "NoncurrentDays")), days(Xml.text(e, "AbortIncompleteMultipartUpload", "DaysAfterInitiation")), "true".equals(Xml.text(e, "Expiration", "ExpiredObjectDeleteMarker")));
      if (rule.days() + rule.oldVersionDays() + rule.uploadDays() == 0 && !rule.loneMarkers()) throw Refused.request("Une règle doit prévoir au moins une action.");
      rules.add(rule);
    }
    if (rules.isEmpty() || rules.size() > 1000) throw Xml.malformed();
    return rules;
  }

  private static int days(String text) {
    if (text == null) return 0;
    try {
      int days = Integer.parseInt(text.trim());
      if (days > 0) return days;
    } catch (NumberFormatException e) { /* Refusé ci-dessous. */ }
    throw Refused.argument("Un nombre de jours doit être un entier positif.");
  }

  // ---------------------------------------------------------------- listes

  private static int max(Exchange x, String name) {
    try {
      int max = Integer.parseInt(x.query.getOrDefault(name, "1000"));
      if (max >= 0) return Math.min(max, 1000);
    } catch (NumberFormatException e) { /* Refusé ci-dessous. */ }
    throw Refused.argument(name + " doit être un entier positif.");
  }

  private static String blankToNull(String s) { return s == null || s.isEmpty() ? null : s; }

  private void list(Exchange x) throws IOException {
    boolean two = "2".equals(x.query.get("list-type"));
    String prefix = x.query.getOrDefault("prefix", ""), delimiter = x.query.getOrDefault("delimiter", ""), token = blankToNull(x.query.get("continuation-token"));
    String start = blankToNull(x.query.get(two ? "start-after" : "marker")), after = start;
    if (two && token != null) {
      try { after = new String(Base64.getUrlDecoder().decode(token), StandardCharsets.UTF_8); } catch (IllegalArgumentException e) { throw Refused.argument("La marque de reprise est illisible."); }
    }
    int max = max(x, "max-keys");
    Store.Page page = store.list(x.bucket, prefix, delimiter, after, null, max, false);
    boolean url = "url".equals(x.query.get("encoding-type"));
    Xml xml = Xml.root("ListBucketResult").put("Name", x.bucket).put("Prefix", name(prefix, url)).put("Delimiter", name(blankToNull(delimiter), url)).put("MaxKeys", max).put("EncodingType", url ? "url" : null).put("IsTruncated", page.next() != null);
    if (two) {
      xml.put("KeyCount", page.entries().size()).put("ContinuationToken", token).put("StartAfter", name(start, url));
      if (page.next() != null) xml.put("NextContinuationToken", Base64.getUrlEncoder().withoutPadding().encodeToString(page.next().getBytes(StandardCharsets.UTF_8)));
    } else xml.put("Marker", start == null ? "" : name(start, url)).put("NextMarker", delimiter.isEmpty() ? null : name(page.next(), url));
    for (Store.Entry e : page.entries()) if (e.version() != null) entry(xml.open("Contents"), e, url).close();
    folders(xml, page, url);
    x.xml(xml);
  }

  private static Xml entry(Xml xml, Store.Entry e, boolean url) {
    Version v = e.version();
    xml.put("Key", name(e.key(), url)).put("LastModified", iso(v.time()));
    if (v.marker()) return xml;
    xml.put("ETag", '"' + v.etag() + '"').put("Size", v.size()).put("StorageClass", "STANDARD");
    if (v.checksum() != null) xml.put("ChecksumAlgorithm", v.checksum().algorithm()).put("ChecksumType", v.checksum().whole() ? "FULL_OBJECT" : "COMPOSITE");
    return xml;
  }

  private static void folders(Xml xml, Store.Page page, boolean url) {
    for (Store.Entry e : page.entries()) if (e.version() == null) xml.open("CommonPrefixes").put("Prefix", name(e.key(), url)).close();
  }

  private void listVersions(Exchange x) throws IOException {
    String prefix = x.query.getOrDefault("prefix", ""), delimiter = x.query.getOrDefault("delimiter", ""), after = blankToNull(x.query.get("key-marker")), id = blankToNull(x.query.get("version-id-marker"));
    if (id != null && after == null) throw Refused.argument("version-id-marker demande aussi key-marker.");
    int max = max(x, "max-keys");
    Store.Page page = store.list(x.bucket, prefix, delimiter, after, id, max, true);
    boolean url = "url".equals(x.query.get("encoding-type"));
    Xml xml = Xml.root("ListVersionsResult").put("Name", x.bucket).put("Prefix", name(prefix, url)).put("KeyMarker", after == null ? "" : name(after, url)).put("VersionIdMarker", id == null ? "" : id)
        .put("NextKeyMarker", name(page.next(), url)).put("NextVersionIdMarker", page.nextId()).put("Delimiter", name(blankToNull(delimiter), url)).put("MaxKeys", max).put("EncodingType", url ? "url" : null).put("IsTruncated", page.next() != null);
    for (Store.Entry e : page.entries()) {
      if (e.version() == null) continue;
      entry(xml.open(e.version().marker() ? "DeleteMarker" : "Version"), e, url).put("VersionId", e.version().id()).put("IsLatest", e.latest()).close();
    }
    folders(xml, page, url);
    x.xml(xml);
  }

  private void listUploads(Exchange x) throws IOException {
    String prefix = x.query.getOrDefault("prefix", ""), after = blankToNull(x.query.get("key-marker")), id = x.query.getOrDefault("upload-id-marker", "");
    int max = max(x, "max-uploads");
    boolean url = "url".equals(x.query.get("encoding-type"));
    List<Catalog.Upload> all = store.bucket(x.bucket).uploads.values().stream().filter(u -> u.about.key().startsWith(prefix))
        .filter(u -> after == null || Catalog.BYTES.compare(u.about.key(), after) > 0 || u.about.key().equals(after) && !id.isEmpty() && u.about.id().compareTo(id) > 0)
        .sorted((a, b) -> { int c = Catalog.BYTES.compare(a.about.key(), b.about.key()); return c != 0 ? c : a.about.id().compareTo(b.about.id()); }).limit(max + 1L).toList();
    boolean more = all.size() > max;
    List<Catalog.Upload> shown = more ? all.subList(0, max) : all;
    Xml xml = Xml.root("ListMultipartUploadsResult").put("Bucket", x.bucket).put("KeyMarker", after == null ? "" : name(after, url)).put("UploadIdMarker", id).put("Prefix", name(prefix, url)).put("MaxUploads", max).put("EncodingType", url ? "url" : null).put("IsTruncated", more);
    if (more && !shown.isEmpty()) xml.put("NextKeyMarker", name(shown.getLast().about.key(), url)).put("NextUploadIdMarker", shown.getLast().about.id());
    for (Catalog.Upload u : shown) xml.open("Upload").put("Key", name(u.about.key(), url)).put("UploadId", u.about.id()).put("StorageClass", "STANDARD").put("Initiated", iso(u.about.time())).close();
    x.xml(xml);
  }

  private static String name(String text, boolean url) { return text == null || !url ? text : Uri.encode(text, true); }
  private static String iso(long millis) { return ISO.format(Instant.ofEpochMilli(millis)); }

  // ---------------------------------------------------------------- objets

  private void object(Exchange x) throws IOException {
    boolean upload = x.has("uploadId");
    switch (x.method) {
      case "GET", "HEAD" -> {
        x.need(false);
        if (upload && x.method.equals("GET")) listParts(x);
        else if (x.has("tagging")) tagging(x);
        else if (x.has("acl")) { store.find(x.bucket, x.key, x.version()); x.xml(acl()); }
        else if (x.has("attributes")) throw notSupported("GetObjectAttributes");
        else if (x.has("retention") || x.has("legal-hold")) throw new Refused(404, "NoSuchObjectLockConfiguration", "Aucun verrou n'est posé.");
        else get(x);
      }
      case "PUT" -> {
        x.need(true);
        if (upload) putPart(x);
        else if (x.has("tagging")) { Element e = x.readXml("Tagging"); store.tag(x.bucket, x.key, x.version(), tags(e)); x.done(200); }
        else if (x.has("acl")) x.done(200);
        else if (x.has("retention") || x.has("legal-hold")) throw notSupported("le verrouillage d'objets");
        else if (x.header("x-amz-copy-source") != null) copy(x);
        else put(x);
      }
      case "POST" -> {
        x.need(true);
        if (x.has("uploads")) startUpload(x);
        else if (upload) complete(x);
        else throw notSupported("cette opération");
      }
      case "DELETE" -> {
        x.need(true);
        if (upload) store.abort(x.bucket, x.key, x.query.get("uploadId"));
        else if (x.has("tagging")) store.tag(x.bucket, x.key, x.version(), Map.of());
        else {
          Store.Deleted d = store.delete(x.bucket, List.of(new Target(x.key, x.version()))).getFirst();
          x.set("x-amz-version-id", d.id());
          if (d.marker()) x.set("x-amz-delete-marker", true);
        }
        x.done(204);
      }
      default -> throw notAllowed();
    }
  }

  private static Map<String, String> described(Exchange x) {
    if (x.header("x-amz-server-side-encryption-customer-algorithm") != null || x.header("x-amz-server-side-encryption") != null) throw notSupported("le chiffrement côté serveur");
    Map<String, String> headers = new LinkedHashMap<>();
    for (String name : KEPT) {
      String value = x.header(name);
      // « aws-chunked » décrit le transport, pas l'objet.
      if (value != null && name.equals("content-encoding")) value = String.join(",", java.util.Arrays.stream(value.split(",")).map(String::trim).filter(v -> !v.equals("aws-chunked") && !v.isEmpty()).toList());
      if (value != null && !value.isEmpty()) headers.put(name, value);
    }
    int size = 0;
    for (HttpField f : x.request.getHeaders()) {
      String name = f.getName().toLowerCase(Locale.ROOT);
      if (!name.startsWith("x-amz-meta-") || headers.containsKey(name)) continue;
      headers.put(name, x.header(name));
      size += name.length() - 11 + x.header(name).length();
    }
    if (size > 2048) throw new Refused(400, "MetadataTooLarge", "Les métadonnées dépassent 2 Kio.");
    return headers;
  }

  private static Map<String, String> tags(Exchange x) {
    String header = x.header("x-amz-tagging");
    return header == null ? Map.of() : checked(new TreeMap<>(Uri.query(header)));
  }

  private static Map<String, String> tags(Element root) {
    Map<String, String> tags = new TreeMap<>();
    for (Element set : Xml.all(root, "TagSet")) for (Element t : Xml.all(set, "Tag")) {
      String key = Xml.text(t, "Key"), value = Xml.text(t, "Value");
      if (key == null || tags.put(key, value == null ? "" : value) != null) throw new Refused(400, "InvalidTag", "Une étiquette manque de nom, ou est donnée deux fois.");
    }
    return checked(tags);
  }

  private static Map<String, String> checked(Map<String, String> tags) {
    if (tags.size() > 10) throw new Refused(400, "BadRequest", "Un objet a dix étiquettes au plus.");
    tags.forEach((k, v) -> { if (k.isEmpty() || k.length() > 128 || v.length() > 256) throw new Refused(400, "InvalidTag", "Une étiquette est trop longue ou vide."); });
    return tags;
  }

  private static Condition condition(Exchange x) {
    String none = x.header("if-none-match"), match = x.header("if-match");
    if (none != null && !none.equals("*")) throw notSupported("If-None-Match avec une empreinte, à l'écriture");
    return new Condition(none != null, match == null ? null : match.replace("\"", ""));
  }

  private void put(Exchange x) throws IOException {
    Map<String, String> headers = described(x), tags = tags(x);
    Condition condition = condition(x);
    store.bucket(x.bucket);
    // Le corps n'est demandé qu'ici : un refus évite au client un long envoi pour rien.
    Body body = new Body(Request.asInputStream(x.request), x.auth, x::header, declared(x));
    var blob = store.blobs.write(body, (b, n) -> {});
    Checksum checksum = body.algorithm == null ? null : new Checksum(body.algorithm, body.sum(), true);
    Version v = store.put(x.bucket, x.key, blob, new About(body.etag(), headers, tags, checksum), condition);
    x.set("ETag", '"' + v.etag() + '"');
    x.set("x-amz-version-id", v.id().equals(Store.NULL) ? null : v.id());
    checksum(x, v.checksum());
    x.done(200);
  }

  private static String declared(Exchange x) {
    String algorithm = x.header("x-amz-sdk-checksum-algorithm");
    if (algorithm == null) algorithm = x.header("x-amz-checksum-algorithm");
    return algorithm == null ? null : algorithm.toUpperCase(Locale.ROOT);
  }

  private static void checksum(Exchange x, Checksum c) {
    if (c == null) return;
    x.set("x-amz-checksum-" + c.algorithm().toLowerCase(Locale.ROOT), c.value());
    x.set("x-amz-checksum-type", c.whole() ? "FULL_OBJECT" : "COMPOSITE");
  }

  private void get(Exchange x) throws IOException {
    Version v = store.hold(x.bucket, x.key, x.version());
    try {
      x.set("x-amz-version-id", store.bucket(x.bucket).versioning == Versioning.OFF ? null : v.id());
      if (v.marker()) {
        x.set("x-amz-delete-marker", true);
        if (x.version() == null) throw Refused.noKey();
        throw new Refused(405, "MethodNotAllowed", "Cette version est un marqueur de suppression.");
      }
      String etag = '"' + v.etag() + '"';
      x.set("ETag", etag);
      x.set("Last-Modified", HTTP_DATE.format(Instant.ofEpochMilli(v.time())));
      if (unchanged(x, v)) { v.headers().forEach((n, value) -> { if (n.equals("cache-control") || n.equals("expires")) x.set(n, value); }); x.done(304); return; }
      x.set("Accept-Ranges", "bytes");
      x.set("Content-Type", "binary/octet-stream");
      v.headers().forEach(x::set);
      for (String name : KEPT) if (x.has("response-" + name)) x.set(name, x.query.get("response-" + name));
      if (!v.tags().isEmpty()) x.set("x-amz-tagging-count", v.tags().size());
      // Une page web rangée ici s'ouvrirait avec les droits de la console, qui est à la même adresse. Ceci l'isole.
      x.set("Content-Security-Policy", "sandbox");
      x.set("X-Content-Type-Options", "nosniff");
      long from = 0, length = v.size();
      int status = 200;
      String number = x.query.get("partNumber"), range = x.header("range");
      if (number != null) {
        int n;
        try { n = Integer.parseInt(number); } catch (NumberFormatException e) { n = 0; }
        int count = Math.max(1, v.blobs().size());
        if (n < 1 || n > count) throw new Refused(416, "InvalidPartNumber", "Cet objet n'a pas de partie " + number + ".");
        if (v.multipart()) {
          for (int i = 0; i < n - 1; i++) from += v.blobs().get(i).size();
          length = v.blobs().isEmpty() ? 0 : v.blobs().get(n - 1).size();
          x.set("x-amz-mp-parts-count", count);
        }
        if (v.size() > 0) { status = 206; x.set("Content-Range", "bytes " + from + "-" + (from + length - 1) + "/" + v.size()); }
      } else if (range != null) {
        long[] asked = range(range, v.size());
        if (asked != null) {
          from = asked[0];
          length = asked[1] - from + 1;
          status = 206;
          x.set("Content-Range", "bytes " + from + "-" + asked[1] + "/" + v.size());
        }
      }
      if ("ENABLED".equalsIgnoreCase(x.header("x-amz-checksum-mode")) && status == 200) checksum(x, v.checksum());
      x.response.setStatus(status);
      x.set("Content-Length", length);
      try (OutputStream out = Content.Sink.asOutputStream(x.response)) { if (x.method.equals("GET")) store.read(v, from, length, out); }
    } finally {
      store.release(v);
    }
  }

  /** Vrai s'il faut répondre 304. Lève 412 si une condition n'est pas remplie. */
  private static boolean unchanged(Exchange x, Version v) {
    String match = x.header("if-match"), none = x.header("if-none-match");
    long seconds = v.time() / 1000;
    if (match != null) { if (!lists(match, v.etag())) throw Refused.precondition(); }
    else {
      Long since = date(x.header("if-unmodified-since"));
      if (since != null && seconds > since) throw Refused.precondition();
    }
    if (none != null) return lists(none, v.etag());
    Long since = date(x.header("if-modified-since"));
    return since != null && seconds <= since;
  }

  private static boolean lists(String header, String etag) {
    for (String e : header.split(",")) { String t = e.trim().replaceFirst("^W/", "").replace("\"", ""); if (t.equals("*") || t.equals(etag)) return true; }
    return false;
  }

  private static Long date(String header) {
    try {
      return header == null ? null : ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond();
    } catch (DateTimeParseException e) {
      return null;
    }
  }

  /** Premier et dernier octet demandés ; null pour tout l'objet, comme S3 quand l'en-tête n'est pas compris. */
  static long[] range(String header, long size) {
    var m = java.util.regex.Pattern.compile("bytes=(\\d{0,18})-(\\d{0,18})").matcher(header.replace(" ", ""));
    if (!m.matches() || m.group(1).isEmpty() && m.group(2).isEmpty()) return null;
    long from, to;
    if (m.group(1).isEmpty()) {
      from = Math.max(0, size - Long.parseLong(m.group(2)));
      to = size - 1;
      if (m.group(2).matches("0+")) from = size;
    } else {
      from = Long.parseLong(m.group(1));
      to = m.group(2).isEmpty() ? size - 1 : Math.min(size - 1, Long.parseLong(m.group(2)));
      if (!m.group(2).isEmpty() && Long.parseLong(m.group(2)) < from) return null;
    }
    if (from >= size) throw new Refused(416, "InvalidRange", "La portion demandée est au-delà de la fin de l'objet.");
    return new long[] {from, to};
  }

  // ---------------------------------------------------------------- copie

  private record Source(String bucket, String key, String id) {}

  private Source source(Exchange x) {
    String raw = x.header("x-amz-copy-source");
    int q = raw.indexOf("?versionId=");
    String path = Uri.decode(q < 0 ? raw : raw.substring(0, q), false), id = q < 0 ? null : raw.substring(q + 11);
    if (path.startsWith("/")) path = path.substring(1);
    int cut = path.indexOf('/');
    if (cut < 1 || cut == path.length() - 1) throw Refused.argument("La source de la copie est mal écrite.");
    allow(x.auth.key(), path.substring(0, cut), false);
    return new Source(path.substring(0, cut), path.substring(cut + 1), id);
  }

  private static void conditions(Exchange x, Version v) {
    String match = x.header("x-amz-copy-source-if-match"), none = x.header("x-amz-copy-source-if-none-match");
    Long modified = date(x.header("x-amz-copy-source-if-modified-since")), unmodified = date(x.header("x-amz-copy-source-if-unmodified-since"));
    if (match != null && !lists(match, v.etag()) || none != null && lists(none, v.etag()) || modified != null && v.time() / 1000 <= modified || match == null && unmodified != null && v.time() / 1000 > unmodified) throw Refused.precondition();
  }

  private void copy(Exchange x) throws IOException {
    Source from = source(x);
    Version source = store.find(from.bucket, from.key, from.id);
    if (source.marker()) throw Refused.noKey();
    conditions(x, source);
    boolean replace = "REPLACE".equalsIgnoreCase(x.header("x-amz-metadata-directive")), retag = "REPLACE".equalsIgnoreCase(x.header("x-amz-tagging-directive"));
    if (from.bucket.equals(x.bucket) && from.key.equals(x.key) && from.id == null && !replace && !retag) throw Refused.request("Copier un objet sur lui-même sans rien changer n'a pas d'effet.");
    if (source.size() > 5L << 30) throw Refused.request("Au-delà de 5 Gio, la copie se fait en plusieurs parties.");
    Version v = store.copy(from.bucket, from.key, source, x.bucket, x.key, replace ? described(x) : null, retag ? tags(x) : null, condition(x));
    x.set("x-amz-version-id", v.id().equals(Store.NULL) ? null : v.id());
    x.set("x-amz-copy-source-version-id", source.id().equals(Store.NULL) ? null : source.id());
    Xml xml = Xml.root("CopyObjectResult").put("LastModified", iso(v.time())).put("ETag", '"' + v.etag() + '"');
    if (v.checksum() != null) sum(xml, v.checksum());
    x.xml(xml);
  }

  private static void sum(Xml xml, Checksum c) { xml.put("Checksum" + c.algorithm(), c.value()); }

  // ---------------------------------------------------------------- envoi en plusieurs parties

  private void startUpload(Exchange x) throws IOException {
    String algorithm = declared(x);
    if (algorithm != null && !fr.silo.core.Checksums.ALL.contains(algorithm)) throw Refused.request("Empreinte inconnue.");
    String type = x.header("x-amz-checksum-type");
    boolean whole = type == null ? "CRC64NVME".equals(algorithm) : type.equals("FULL_OBJECT");
    if (whole && algorithm != null && algorithm.startsWith("SHA")) throw Refused.request("Cette empreinte ne se calcule pas sur l'objet entier.");
    String id = store.startUpload(x.bucket, x.key, described(x), tags(x), algorithm, whole);
    x.set("x-amz-checksum-algorithm", algorithm);
    if (algorithm != null) x.set("x-amz-checksum-type", whole ? "FULL_OBJECT" : "COMPOSITE");
    x.xml(Xml.root("InitiateMultipartUploadResult").put("Bucket", x.bucket).put("Key", x.key).put("UploadId", id));
  }

  private void putPart(Exchange x) throws IOException {
    String id = x.query.get("uploadId");
    Catalog.Upload upload = store.upload(x.bucket, x.key, id);
    int number;
    try { number = Integer.parseInt(x.query.getOrDefault("partNumber", "")); } catch (NumberFormatException e) { throw Refused.argument("Le numéro de partie manque."); }
    if (x.header("x-amz-copy-source") != null) { copyPart(x, upload, id, number); return; }
    Body body = new Body(Request.asInputStream(x.request), x.auth, x::header, upload.about.algorithm());
    if (upload.about.algorithm() != null && !upload.about.algorithm().equals(body.algorithm)) throw Refused.request("L'envoi a été ouvert avec l'empreinte " + upload.about.algorithm() + ".");
    var blob = store.blobs.write(body, (b, n) -> {});
    Part part = store.putPart(x.bucket, x.key, id, number, blob, body.etag(), body.algorithm == null ? null : new Checksum(body.algorithm, body.sum(), true));
    x.set("ETag", '"' + part.etag() + '"');
    if (part.checksum() != null) x.set("x-amz-checksum-" + part.checksum().algorithm().toLowerCase(Locale.ROOT), part.checksum().value());
    x.done(200);
  }

  /** Copie une portion d'un objet comme partie : le contenu est relu, car ses bornes sont quelconques. */
  private void copyPart(Exchange x, Catalog.Upload upload, String id, int number) throws IOException {
    Source from = source(x);
    Version source = store.hold(from.bucket, from.key, from.id);
    try {
      if (source.marker()) throw Refused.noKey();
      conditions(x, source);
      String asked = x.header("x-amz-copy-source-range");
      long[] range = asked == null ? new long[] {0, source.size() - 1} : range(asked, source.size());
      if (range == null) throw Refused.argument("La portion à copier est mal écrite.");
      long length = range[1] - range[0] + 1;
      if (length > 5L << 30) throw new Refused(400, "EntityTooLarge", "Une partie ne peut pas dépasser 5 Gio.");
      var md5 = fr.silo.core.Checksums.sha("MD5");
      var sum = upload.about.algorithm() == null ? null : fr.silo.core.Checksums.of(upload.about.algorithm());
      var blob = store.blobs.write(reader(source, range[0], length), (b, n) -> { md5.update(b, 0, n); if (sum != null) sum.update(b, n); });
      Part part = store.putPart(x.bucket, x.key, id, number, blob, Signature.hex(md5.digest()), sum == null ? null : new Checksum(upload.about.algorithm(), sum.base64(), true));
      Xml xml = Xml.root("CopyPartResult").put("LastModified", iso(part.time())).put("ETag", '"' + part.etag() + '"');
      if (part.checksum() != null) sum(xml, part.checksum());
      x.xml(xml);
    } finally {
      store.release(source);
    }
  }

  private InputStream reader(Version source, long from, long length) {
    return new InputStream() {
      private long at;
      private byte[] buffer = new byte[0];
      private int used;

      private boolean fill() throws IOException {
        if (used < buffer.length) return true;
        if (at == length) return false;
        ByteArrayOutputStream out = new ByteArrayOutputStream(1 << 20);
        long n = Math.min(1 << 20, length - at);
        store.read(source, from + at, n, out);
        at += n;
        buffer = out.toByteArray();
        used = 0;
        return true;
      }

      @Override public int read() throws IOException { return fill() ? buffer[used++] & 255 : -1; }

      @Override public int read(byte[] b, int offset, int n) throws IOException {
        if (n == 0) return 0;
        if (!fill()) return -1;
        int read = Math.min(n, buffer.length - used);
        System.arraycopy(buffer, used, b, offset, read);
        used += read;
        return read;
      }
    };
  }

  private void complete(Exchange x) throws IOException {
    List<Chosen> parts = new ArrayList<>();
    for (Element e : Xml.all(x.readXml("CompleteMultipartUpload"), "Part")) {
      String number = Xml.text(e, "PartNumber"), etag = Xml.text(e, "ETag"), sum = null;
      if (number == null || etag == null) throw Xml.malformed();
      for (String a : fr.silo.core.Checksums.ALL) if (Xml.text(e, "Checksum" + a) != null) sum = Xml.text(e, "Checksum" + a);
      try { parts.add(new Chosen(Integer.parseInt(number.trim()), etag.trim().replace("\"", ""), sum)); } catch (NumberFormatException bad) { throw Xml.malformed(); }
    }
    Version v = store.complete(x.bucket, x.key, x.query.get("uploadId"), parts, condition(x));
    x.set("x-amz-version-id", v.id().equals(Store.NULL) ? null : v.id());
    Xml xml = Xml.root("CompleteMultipartUploadResult").put("Location", "/" + x.bucket + "/" + Uri.encode(x.key, true)).put("Bucket", x.bucket).put("Key", x.key).put("ETag", '"' + v.etag() + '"');
    if (v.checksum() != null) { sum(xml, v.checksum()); xml.put("ChecksumType", v.checksum().whole() ? "FULL_OBJECT" : "COMPOSITE"); }
    x.xml(xml);
  }

  private void listParts(Exchange x) throws IOException {
    Catalog.Upload upload = store.upload(x.bucket, x.key, x.query.get("uploadId"));
    int max = max(x, "max-parts"), after;
    try { after = Integer.parseInt(x.query.getOrDefault("part-number-marker", "0")); } catch (NumberFormatException e) { throw Refused.argument("part-number-marker est illisible."); }
    Collection<Part> rest = upload.parts.tailMap(after, false).values();
    List<Part> shown = rest.stream().limit(max).toList();
    boolean more = rest.size() > shown.size();
    Xml xml = Xml.root("ListPartsResult").put("Bucket", x.bucket).put("Key", x.key).put("UploadId", upload.about.id()).put("StorageClass", "STANDARD").put("PartNumberMarker", after).put("MaxParts", max).put("IsTruncated", more);
    if (more && !shown.isEmpty()) xml.put("NextPartNumberMarker", shown.getLast().number());
    if (upload.about.algorithm() != null) xml.put("ChecksumAlgorithm", upload.about.algorithm()).put("ChecksumType", upload.about.whole() ? "FULL_OBJECT" : "COMPOSITE");
    for (Part p : shown) {
      xml.open("Part").put("PartNumber", p.number()).put("LastModified", iso(p.time())).put("ETag", '"' + p.etag() + '"').put("Size", p.blob().size());
      if (p.checksum() != null) sum(xml, p.checksum());
      xml.close();
    }
    x.xml(xml);
  }

  // ---------------------------------------------------------------- suppressions groupées, étiquettes

  private void deleteMany(Exchange x) throws IOException {
    Element root = x.readXml("Delete");
    List<Target> targets = new ArrayList<>();
    for (Element e : Xml.all(root, "Object")) {
      String key = Xml.text(e, "Key");
      if (key == null || key.isEmpty()) throw Xml.malformed();
      targets.add(new Target(key, blankToNull(Xml.text(e, "VersionId"))));
    }
    if (targets.isEmpty() || targets.size() > 1000) throw Xml.malformed();
    List<Store.Deleted> deleted = store.delete(x.bucket, targets);
    Xml xml = Xml.root("DeleteResult");
    if (!"true".equals(Xml.text(root, "Quiet"))) {
      for (int i = 0; i < deleted.size(); i++) {
        Store.Deleted d = deleted.get(i);
        xml.open("Deleted").put("Key", d.key()).put("VersionId", targets.get(i).id());
        if (d.marker()) xml.put("DeleteMarker", true).put("DeleteMarkerVersionId", d.id());
        xml.close();
      }
    }
    x.xml(xml);
  }

  private void tagging(Exchange x) throws IOException {
    Version v = store.find(x.bucket, x.key, x.version());
    if (v.marker()) throw Refused.noKey();
    Xml xml = Xml.root("Tagging").open("TagSet");
    v.tags().forEach((k, value) -> xml.open("Tag").put("Key", k).put("Value", value).close());
    x.xml(xml);
  }

  /** Réponse d'erreur, dans la forme que les clients savent lire. */
  public static byte[] error(Refused e, String resource, String id) {
    return Xml.root("Error").put("Code", e.code).put("Message", e.getMessage()).put("Resource", resource).put("RequestId", id).bytes();
  }
}
