package fr.silo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.*;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/** Le client officiel d'Amazon contre un vrai serveur. */
class S3Test {
  private static final String KEY = "racine", SECRET = "un-secret-bien-assez-long";
  @TempDir static Path folder;
  private static App app;
  private static S3Client s3;
  private static final HttpClient HTTP = HttpClient.newHttpClient();
  private static final ObjectMapper JSON = new ObjectMapper();
  private final Random random = new Random(5);

  @BeforeAll
  static void start() throws Exception {
    app = new App(new App.Config(0, IntStream.range(0, 4).mapToObj(i -> folder.resolve("d" + i)).toList(), 1, 0, KEY, SECRET, "s3.test")).start();
    s3 = client(KEY, SECRET);
  }

  @AfterAll
  static void stop() throws Exception { app.close(); }

  private static String base() { return "http://localhost:" + app.port(); }

  private static S3Client client(String key, String secret) {
    return S3Client.builder().endpointOverride(URI.create(base())).region(Region.US_EAST_1).credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(key, secret)))
        .serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build()).build();
  }

  private String bucket() {
    String name = "essai-" + UUID.randomUUID();
    s3.createBucket(b -> b.bucket(name));
    return name;
  }

  private byte[] bytes(int size) { byte[] b = new byte[size]; random.nextBytes(b); return b; }
  private static byte[] get(String bucket, String key) { return s3.getObjectAsBytes(b -> b.bucket(bucket).key(key)).asByteArray(); }
  private static void put(String bucket, String key, String text) { s3.putObject(b -> b.bucket(bucket).key(key), RequestBody.fromString(text)); }

  private static void refused(int status, String code, org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
    assertThatThrownBy(call).isInstanceOfSatisfying(S3Exception.class, e -> { assertThat(e.statusCode()).isEqualTo(status); if (code != null) assertThat(e.awsErrorDetails().errorCode()).isEqualTo(code); });
  }

  @Test
  void keepsContentAndDescription() {
    String bucket = bucket();
    byte[] content = bytes(2_300_000);
    PutObjectResponse put = s3.putObject(b -> b.bucket(bucket).key("a/b.bin").contentType("application/x-essai").cacheControl("max-age=5").metadata(Map.of("auteur", "camille")).tagging("genre=essai&n=1"), RequestBody.fromBytes(content));
    ResponseBytes<GetObjectResponse> got = s3.getObjectAsBytes(b -> b.bucket(bucket).key("a/b.bin").checksumMode(ChecksumMode.ENABLED));
    assertThat(got.asByteArray()).isEqualTo(content);
    assertThat(got.response().eTag()).isEqualTo(put.eTag());
    assertThat(got.response().contentType()).isEqualTo("application/x-essai");
    assertThat(got.response().cacheControl()).isEqualTo("max-age=5");
    assertThat(got.response().contentEncoding()).isNull();
    assertThat(got.response().metadata()).containsEntry("auteur", "camille");
    assertThat(got.response().checksumCRC32()).isEqualTo(put.checksumCRC32()).isNotNull();
    assertThat(s3.getObjectTagging(b -> b.bucket(bucket).key("a/b.bin")).tagSet()).hasSize(2);
    for (String range : List.of("bytes=0-0", "bytes=1048570-1048590", "bytes=300000-2100000", "bytes=-7")) {
      long[] r = range.startsWith("bytes=-") ? new long[] {content.length - 7, content.length - 1} : java.util.Arrays.stream(range.substring(6).split("-")).mapToLong(Long::parseLong).toArray();
      ResponseBytes<GetObjectResponse> part = s3.getObjectAsBytes(b -> b.bucket(bucket).key("a/b.bin").range(range));
      assertThat(part.asByteArray()).isEqualTo(java.util.Arrays.copyOfRange(content, (int) r[0], (int) r[1] + 1));
      assertThat(part.response().contentRange()).isEqualTo("bytes " + r[0] + "-" + r[1] + "/" + content.length);
    }
    HeadObjectResponse head = s3.headObject(b -> b.bucket(bucket).key("a/b.bin"));
    assertThat(head.contentLength()).isEqualTo(content.length);
    refused(304, null, () -> s3.getObject(b -> b.bucket(bucket).key("a/b.bin").ifNoneMatch(put.eTag())));
    refused(412, "PreconditionFailed", () -> s3.getObject(b -> b.bucket(bucket).key("a/b.bin").ifMatch("\"autre\"")));
    refused(416, "InvalidRange", () -> s3.getObject(b -> b.bucket(bucket).key("a/b.bin").range("bytes=9000000-")));
    refused(404, "NoSuchKey", () -> get(bucket, "absent"));
    refused(404, "NoSuchBucket", () -> get("absent-du-tout", "x"));
    refused(404, null, () -> s3.headObject(b -> b.bucket(bucket).key("absent")));
  }

  @Test
  void acceptsEveryChecksum() {
    String bucket = bucket();
    for (ChecksumAlgorithm a : List.of(ChecksumAlgorithm.CRC32, ChecksumAlgorithm.CRC32_C, ChecksumAlgorithm.SHA1, ChecksumAlgorithm.SHA256)) {
      byte[] content = bytes(300_000);
      s3.putObject(b -> b.bucket(bucket).key(a.toString()).checksumAlgorithm(a), RequestBody.fromBytes(content));
      // Le client recalcule l'empreinte à la lecture et échoue si elle diffère.
      assertThat(s3.getObjectAsBytes(b -> b.bucket(bucket).key(a.toString()).checksumMode(ChecksumMode.ENABLED)).asByteArray()).isEqualTo(content);
    }
    refused(400, "BadDigest", () -> s3.putObject(b -> b.bucket(bucket).key("faux").checksumCRC32("AAAAAA=="), RequestBody.fromString("abc")));
    refused(400, "BadDigest", () -> s3.putObject(b -> b.bucket(bucket).key("faux").contentMD5("1B2M2Y8AsgTpgAmY7PhCfg=="), RequestBody.fromString("abc")));
    refused(404, "NoSuchKey", () -> get(bucket, "faux"));
  }

  @Test
  void acceptsAwkwardKeys() {
    String bucket = bucket();
    List<String> keys = List.of("a//b", "../secret", "a/../b", "./x", "é 😀+%25", "x?y#z&k=v", "fin/", "a%2Fb", "espace ", "'\"<>&*()", "~-_.", "\\a\\b", "日本語/ファイル");
    for (String k : keys) put(bucket, k, k);
    for (String k : keys) assertThat(new String(get(bucket, k), StandardCharsets.UTF_8)).isEqualTo(k);
    assertThat(s3.listObjectsV2(b -> b.bucket(bucket)).contents().stream().map(S3Object::key)).containsExactlyInAnyOrderElementsOf(keys);
    List<ObjectIdentifier> ids = keys.stream().map(k -> ObjectIdentifier.builder().key(k).build()).toList();
    assertThat(s3.deleteObjects(b -> b.bucket(bucket).delete(d -> d.objects(ids))).deleted()).hasSize(keys.size());
    s3.deleteBucket(b -> b.bucket(bucket));
  }

  @Test
  void assemblesParts() {
    String bucket = bucket();
    for (ChecksumType type : ChecksumType.knownValues()) {
      String key = "gros-" + type;
      String id = s3.createMultipartUpload(b -> b.bucket(bucket).key(key).contentType("video/mp4").checksumAlgorithm(ChecksumAlgorithm.CRC32_C).checksumType(type)).uploadId();
      byte[] all = bytes(5_242_880 + 5_300_000 + 1234);
      int[] cuts = {0, 5_242_880, 5_242_880 + 5_300_000, all.length};
      List<CompletedPart> parts = new ArrayList<>();
      for (int n : new int[] {3, 1, 2}) {
        UploadPartResponse r = s3.uploadPart(b -> b.bucket(bucket).key(key).uploadId(id).partNumber(n).checksumAlgorithm(ChecksumAlgorithm.CRC32_C), RequestBody.fromBytes(java.util.Arrays.copyOfRange(all, cuts[n - 1], cuts[n])));
        parts.add(CompletedPart.builder().partNumber(n).eTag(r.eTag()).checksumCRC32C(r.checksumCRC32C()).build());
      }
      assertThat(s3.listParts(b -> b.bucket(bucket).key(key).uploadId(id).maxParts(2)).nextPartNumberMarker()).isEqualTo(2);
      assertThat(s3.listMultipartUploads(b -> b.bucket(bucket)).uploads()).hasSize(1);
      refused(400, "InvalidPartOrder", () -> s3.completeMultipartUpload(b -> b.bucket(bucket).key(key).uploadId(id).multipartUpload(m -> m.parts(parts))));
      parts.sort(java.util.Comparator.comparing(CompletedPart::partNumber));
      refused(400, "InvalidPart", () -> s3.completeMultipartUpload(b -> b.bucket(bucket).key(key).uploadId(id).multipartUpload(m -> m.parts(parts.get(0), parts.get(1).toBuilder().eTag("\"0\"").build()))));
      CompleteMultipartUploadResponse done = s3.completeMultipartUpload(b -> b.bucket(bucket).key(key).uploadId(id).multipartUpload(m -> m.parts(parts)));
      assertThat(done.eTag()).endsWith("-3\"");
      ResponseBytes<GetObjectResponse> got = s3.getObjectAsBytes(b -> b.bucket(bucket).key(key).checksumMode(ChecksumMode.ENABLED));
      assertThat(got.asByteArray()).isEqualTo(all);
      assertThat(got.response().contentType()).isEqualTo("video/mp4");
      assertThat(got.response().checksumCRC32C()).isEqualTo(done.checksumCRC32C());
      if (type == ChecksumType.FULL_OBJECT) {
        java.util.zip.CRC32C crc = new java.util.zip.CRC32C();
        crc.update(all);
        assertThat(java.util.Base64.getDecoder().decode(done.checksumCRC32C())).isEqualTo(java.nio.ByteBuffer.allocate(4).putInt((int) crc.getValue()).array());
      } else assertThat(done.checksumCRC32C()).endsWith("-3");
      assertThat(s3.getObjectAsBytes(b -> b.bucket(bucket).key(key).range("bytes=5242870-5242890")).asByteArray()).isEqualTo(java.util.Arrays.copyOfRange(all, 5_242_870, 5_242_891));
      assertThat(s3.getObjectAsBytes(b -> b.bucket(bucket).key(key).partNumber(3)).asByteArray()).hasSize(1234);
      refused(404, "NoSuchUpload", () -> s3.abortMultipartUpload(b -> b.bucket(bucket).key(key).uploadId(id)));
      // Copie d'une portion, à cheval sur deux parties.
      String copy = s3.createMultipartUpload(b -> b.bucket(bucket).key("copie")).uploadId();
      CopyPartResult part = s3.uploadPartCopy(b -> b.sourceBucket(bucket).sourceKey(key).destinationBucket(bucket).destinationKey("copie").uploadId(copy).partNumber(1).copySourceRange("bytes=1000-6000000")).copyPartResult();
      s3.completeMultipartUpload(b -> b.bucket(bucket).key("copie").uploadId(copy).multipartUpload(m -> m.parts(p -> p.partNumber(1).eTag(part.eTag()))));
      assertThat(get(bucket, "copie")).isEqualTo(java.util.Arrays.copyOfRange(all, 1000, 6_000_001));
    }
    String small = s3.createMultipartUpload(b -> b.bucket(bucket).key("petit")).uploadId();
    List<CompletedPart> parts = new ArrayList<>();
    for (int n = 1; n <= 2; n++) { int number = n; parts.add(CompletedPart.builder().partNumber(n).eTag(s3.uploadPart(b -> b.bucket(bucket).key("petit").uploadId(small).partNumber(number), RequestBody.fromString("abc")).eTag()).build()); }
    refused(400, "EntityTooSmall", () -> s3.completeMultipartUpload(b -> b.bucket(bucket).key("petit").uploadId(small).multipartUpload(m -> m.parts(parts))));
    s3.abortMultipartUpload(b -> b.bucket(bucket).key("petit").uploadId(small));
  }

  @Test
  void keepsHistory() {
    String bucket = bucket();
    put(bucket, "k", "avant");
    s3.putBucketVersioning(b -> b.bucket(bucket).versioningConfiguration(v -> v.status(BucketVersioningStatus.ENABLED)));
    String one = s3.putObject(b -> b.bucket(bucket).key("k"), RequestBody.fromString("un")).versionId();
    DeleteObjectResponse deleted = s3.deleteObject(b -> b.bucket(bucket).key("k"));
    assertThat(deleted.deleteMarker()).isTrue();
    refused(404, "NoSuchKey", () -> get(bucket, "k"));
    assertThat(s3.listObjectsV2(b -> b.bucket(bucket)).contents()).isEmpty();
    assertThat(s3.getObjectAsBytes(b -> b.bucket(bucket).key("k").versionId(one)).asUtf8String()).isEqualTo("un");
    assertThat(s3.getObjectAsBytes(b -> b.bucket(bucket).key("k").versionId("null")).asUtf8String()).isEqualTo("avant");
    ListObjectVersionsResponse all = s3.listObjectVersions(b -> b.bucket(bucket));
    assertThat(all.versions()).hasSize(2);
    assertThat(all.deleteMarkers()).singleElement().matches(DeleteMarkerEntry::isLatest);
    s3.deleteObject(b -> b.bucket(bucket).key("k").versionId(deleted.versionId()));
    assertThat(new String(get(bucket, "k"))).isEqualTo("un");
    s3.putBucketVersioning(b -> b.bucket(bucket).versioningConfiguration(v -> v.status(BucketVersioningStatus.SUSPENDED)));
    put(bucket, "k", "remplacé");
    assertThat(s3.listObjectVersions(b -> b.bucket(bucket)).versions().stream().map(ObjectVersion::versionId)).containsExactly("null", one);
    refused(409, "BucketNotEmpty", () -> s3.deleteBucket(b -> b.bucket(bucket)));
    // Page par page, une version à la fois.
    List<String> seen = new ArrayList<>();
    s3.listObjectVersionsPaginator(b -> b.bucket(bucket).maxKeys(1)).versions().forEach(v -> seen.add(v.versionId()));
    assertThat(seen).containsExactly("null", one);
  }

  @Test
  void listsByFolderAndByPage() {
    String bucket = bucket();
    for (int i = 0; i < 25; i++) put(bucket, "d" + i % 5 + "/f" + i, "x");
    put(bucket, "racine.txt", "x");
    List<String> keys = new ArrayList<>(), folders = new ArrayList<>();
    s3.listObjectsV2Paginator(b -> b.bucket(bucket).maxKeys(4)).contents().forEach(o -> keys.add(o.key()));
    assertThat(keys).hasSize(26).isSorted();
    s3.listObjectsV2Paginator(b -> b.bucket(bucket).delimiter("/").maxKeys(2)).commonPrefixes().forEach(p -> folders.add(p.prefix()));
    assertThat(folders).containsExactly("d0/", "d1/", "d2/", "d3/", "d4/");
    ListObjectsResponse old = s3.listObjects(b -> b.bucket(bucket).delimiter("/").maxKeys(2));
    assertThat(old.nextMarker()).isEqualTo("d1/");
    assertThat(s3.listObjects(b -> b.bucket(bucket).delimiter("/").marker("d1/")).commonPrefixes()).extracting(CommonPrefix::prefix).containsExactly("d2/", "d3/", "d4/");
    assertThat(s3.listObjectsV2(b -> b.bucket(bucket).startAfter("d4/f9")).contents()).extracting(S3Object::key).containsExactly("racine.txt");
  }

  @Test
  void copiesAndWritesUnderCondition() {
    String bucket = bucket(), other = bucket();
    s3.putObject(b -> b.bucket(bucket).key("a b/é").contentType("text/x").metadata(Map.of("k", "1")), RequestBody.fromString("contenu"));
    s3.copyObject(b -> b.sourceBucket(bucket).sourceKey("a b/é").destinationBucket(other).destinationKey("c"));
    s3.deleteObject(b -> b.bucket(bucket).key("a b/é"));
    assertThat(new String(get(other, "c"))).isEqualTo("contenu");
    s3.copyObject(b -> b.sourceBucket(other).sourceKey("c").destinationBucket(other).destinationKey("c").metadataDirective(MetadataDirective.REPLACE).metadata(Map.of("k", "2")));
    HeadObjectResponse head = s3.headObject(b -> b.bucket(other).key("c"));
    assertThat(head.metadata()).containsEntry("k", "2");
    assertThat(new String(get(other, "c"))).isEqualTo("contenu");
    refused(412, "PreconditionFailed", () -> s3.putObject(b -> b.bucket(other).key("c").ifNoneMatch("*"), RequestBody.fromString("x")));
    refused(412, "PreconditionFailed", () -> s3.putObject(b -> b.bucket(other).key("c").ifMatch("\"autre\""), RequestBody.fromString("x")));
    s3.putObject(b -> b.bucket(other).key("c").ifMatch(head.eTag()), RequestBody.fromString("y"));
    assertThat(new String(get(other, "c"))).isEqualTo("y");
  }

  @Test
  void keepsCleaningRules() {
    String bucket = bucket();
    refused(404, "NoSuchLifecycleConfiguration", () -> s3.getBucketLifecycleConfiguration(b -> b.bucket(bucket)));
    LifecycleRule rule = LifecycleRule.builder().id("r").status(ExpirationStatus.ENABLED).filter(f -> f.prefix("logs/")).expiration(e -> e.days(30)).noncurrentVersionExpiration(e -> e.noncurrentDays(7)).abortIncompleteMultipartUpload(a -> a.daysAfterInitiation(2)).build();
    s3.putBucketLifecycleConfiguration(b -> b.bucket(bucket).lifecycleConfiguration(l -> l.rules(rule)));
    assertThat(s3.getBucketLifecycleConfiguration(b -> b.bucket(bucket)).rules()).containsExactly(rule);
    refused(501, "NotImplemented", () -> s3.putBucketLifecycleConfiguration(b -> b.bucket(bucket).lifecycleConfiguration(l -> l.rules(rule.toBuilder().transitions(t -> t.days(1).storageClass("GLACIER")).build()))));
  }

  @Test
  void linksWorkForAnyoneUntilTampered() throws Exception {
    String bucket = bucket();
    put(bucket, "page web.html", "<script>alert(1)</script>");
    try (S3Presigner signer = S3Presigner.builder().endpointOverride(URI.create(base())).region(Region.EU_WEST_3).credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(KEY, SECRET))).serviceConfiguration(S3Configuration.builder().pathStyleAccessEnabled(true).build()).build()) {
      String url = signer.presignGetObject(b -> b.signatureDuration(Duration.ofMinutes(5)).getObjectRequest(g -> g.bucket(bucket).key("page web.html").responseContentType("text/html"))).url().toString();
      HttpResponse<String> page = HTTP.send(HttpRequest.newBuilder(URI.create(url)).build(), HttpResponse.BodyHandlers.ofString());
      assertThat(page.body()).isEqualTo("<script>alert(1)</script>");
      assertThat(page.headers().firstValue("content-type")).hasValue("text/html");
      // Sans cela, cette page agirait avec les droits de la personne connectée à la console.
      assertThat(page.headers().firstValue("content-security-policy")).hasValue("sandbox");
      assertThat(HTTP.send(HttpRequest.newBuilder(URI.create(url.replace("page%20web", "page%20wec"))).build(), HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(403);
      String send = signer.presignPutObject(b -> b.signatureDuration(Duration.ofMinutes(5)).putObjectRequest(g -> g.bucket(bucket).key("envoi"))).url().toString();
      assertThat(HTTP.send(HttpRequest.newBuilder(URI.create(send)).PUT(HttpRequest.BodyPublishers.ofString("bonjour")).build(), HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(200);
      assertThat(new String(get(bucket, "envoi"))).isEqualTo("bonjour");
    }
    assertThat(HTTP.send(HttpRequest.newBuilder(URI.create(base() + "/" + bucket + "/envoi")).build(), HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(403);
  }

  // ---------------------------------------------------------------- console

  private static HttpResponse<String> api(String cookie, String method, String path, Object body) throws Exception {
    HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base() + "/-/api/" + path)).method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body))).header("Content-Type", "application/json");
    if (cookie != null) b.header("Cookie", cookie);
    return HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
  }

  private static String signIn(String key, String secret) throws Exception {
    HttpResponse<String> r = api(null, "POST", "session", Map.of("key", key, "secret", secret));
    assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
    return r.headers().firstValue("set-cookie").orElseThrow().split(";")[0];
  }

  @Test
  void aLimitedKeyOnlyDoesWhatItMay() throws Exception {
    String mine = bucket(), readable = bucket(), hidden = bucket();
    put(readable, "r", "lisible");
    put(hidden, "h", "caché");
    String root = signIn(KEY, SECRET);
    JsonNode created = JSON.readTree(api(root, "POST", "keys", Map.of("name", "Limitée", "grants", Map.of(mine, "write", readable, "read"))).body());
    String id = created.get("id").asText();
    S3Client limited = client(id, created.get("secret").asText());
    assertThat(limited.listBuckets().buckets()).extracting(Bucket::name).containsExactlyInAnyOrder(mine, readable);
    limited.putObject(b -> b.bucket(mine).key("m"), RequestBody.fromString("ok"));
    assertThat(limited.getObjectAsBytes(b -> b.bucket(readable).key("r")).asUtf8String()).isEqualTo("lisible");
    limited.copyObject(b -> b.sourceBucket(readable).sourceKey("r").destinationBucket(mine).destinationKey("copie"));
    refused(403, "AccessDenied", () -> limited.putObject(b -> b.bucket(readable).key("r"), RequestBody.fromString("non")));
    refused(403, "AccessDenied", () -> limited.deleteObject(b -> b.bucket(readable).key("r")));
    refused(403, "AccessDenied", () -> limited.deleteObjects(b -> b.bucket(readable).delete(d -> d.objects(o -> o.key("r")))));
    refused(403, "AccessDenied", () -> limited.getObjectAsBytes(b -> b.bucket(hidden).key("h")));
    refused(403, "AccessDenied", () -> limited.copyObject(b -> b.sourceBucket(hidden).sourceKey("h").destinationBucket(mine).destinationKey("vol")));
    refused(403, "AccessDenied", () -> limited.createBucket(b -> b.bucket("nouveau-compartiment")));
    refused(403, "AccessDenied", () -> limited.deleteBucket(b -> b.bucket(mine)));

    String cookie = signIn(id, created.get("secret").asText());
    assertThat(JSON.readTree(api(cookie, "GET", "buckets", null).body())).hasSize(2);
    assertThat(api(cookie, "GET", "objects?bucket=" + hidden, null).statusCode()).isEqualTo(403);
    assertThat(api(cookie, "POST", "link", Map.of("bucket", hidden, "key", "h")).statusCode()).isEqualTo(403);
    assertThat(api(cookie, "POST", "link", Map.of("bucket", readable, "key", "r", "method", "PUT")).statusCode()).isEqualTo(403);
    for (String path : List.of("keys", "cluster")) assertThat(api(cookie, "GET", path, null).statusCode()).as(path).isEqualTo(403);
    assertThat(api(cookie, "POST", "keys", Map.of("name", "x", "admin", true)).statusCode()).isEqualTo(403);

    assertThat(api(root, "DELETE", "keys/" + id, null).statusCode()).isEqualTo(204);
    refused(403, "InvalidAccessKeyId", limited::listBuckets);
    assertThat(api(cookie, "GET", "buckets", null).statusCode()).isEqualTo(401);
  }

  @Test
  void refusesForeignOrForgedConsoleCalls() throws Exception {
    assertThat(api(null, "GET", "buckets", null).statusCode()).isEqualTo(401);
    assertThat(api(null, "POST", "session", Map.of("key", KEY, "secret", "faux")).statusCode()).isEqualTo(400);
    String cookie = signIn(KEY, SECRET);
    assertThat(api(cookie.replace("~", "~9"), "GET", "buckets", null).statusCode()).isEqualTo(401);
    HttpRequest form = HttpRequest.newBuilder(URI.create(base() + "/-/api/buckets")).header("Cookie", cookie).header("Content-Type", "text/plain").POST(HttpRequest.BodyPublishers.ofString("{\"name\":\"intrus\"}")).build();
    assertThat(HTTP.send(form, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(400);
    for (String path : List.of("../fr/silo/App.class", "..%2f..%2fsimplelogger.properties", "assets/../../simplelogger.properties")) {
      HttpResponse<String> r = HTTP.send(HttpRequest.newBuilder(URI.create(base() + "/-/" + path)).build(), HttpResponse.BodyHandlers.ofString());
      assertThat(r.body()).as(path).doesNotContain("simpleLogger").doesNotContain("Handler");
    }
  }

  @Test
  void linksAndHistoryFromTheConsole() throws Exception {
    String bucket = bucket(), cookie = signIn(KEY, SECRET);
    assertThat(api(cookie, "PUT", "buckets/" + bucket, Map.of("versioning", "ENABLED", "rules", List.of(Map.of("prefix", "tmp/", "days", 3)))).statusCode()).isEqualTo(204);
    put(bucket, "dossier/é.txt", "un");
    put(bucket, "dossier/é.txt", "deux");
    s3.deleteObject(b -> b.bucket(bucket).key("dossier/é.txt"));
    assertThat(JSON.readTree(api(cookie, "GET", "objects?bucket=" + bucket + "&prefix=dossier/", null).body()).get("entries")).isEmpty();
    assertThat(JSON.readTree(api(cookie, "GET", "objects?deleted=true&bucket=" + bucket + "&prefix=dossier/", null).body()).get("entries")).hasSize(1);
    JsonNode object = JSON.readTree(api(cookie, "GET", "object?bucket=" + bucket + "&key=dossier/%C3%A9.txt", null).body());
    assertThat(object.get("versions")).hasSize(3);
    assertThat(api(cookie, "POST", "restore", Map.of("bucket", bucket, "key", "dossier/é.txt", "version", object.get("versions").get(2).get("id").asText())).statusCode()).isEqualTo(204);
    assertThat(new String(get(bucket, "dossier/é.txt"))).isEqualTo("un");
    String url = JSON.readTree(api(cookie, "POST", "link", Map.of("bucket", bucket, "key", "dossier/é.txt", "download", true)).body()).get("url").asText();
    HttpResponse<String> got = HTTP.send(HttpRequest.newBuilder(URI.create(base() + url)).build(), HttpResponse.BodyHandlers.ofString());
    assertThat(got.body()).isEqualTo("un");
    assertThat(got.headers().firstValue("content-disposition")).hasValue("attachment; filename*=UTF-8''%C3%A9.txt");
  }
}
