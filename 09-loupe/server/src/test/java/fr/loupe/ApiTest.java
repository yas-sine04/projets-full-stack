package fr.loupe;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.Socket;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** L'application entière sur un vrai PostgreSQL, avec de vrais fichiers. */
class ApiTest {
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final HttpClient HTTP = HttpClient.newHttpClient();
  @TempDir static Path data;
  private static TestDatabase database;
  private static Config config;
  private static App app;
  private static int serial;
  private User anna;
  private User ben;
  private long home;

  record Answer(int status, JsonNode body, HttpResponse<byte[]> raw) {
    String message() {
      return body.path("message").asString();
    }
  }

  static final class User {
    final String email;
    final String cookie;

    User(String name) {
      email = name + ++serial + "@exemple.test";
      cookie = send(null, "POST", "/api/accounts", json(Map.of("email", email, "name", name, "password", "mot-de-passe-solide"))).raw.headers().firstValue("Set-Cookie").orElseThrow().split(";")[0];
    }

    Answer get(String path) {
      return send(this, "GET", path, null);
    }

    Answer call(String method, String path, Object body) {
      return send(this, method, path, body == null ? null : json(body));
    }

    Answer upload(long collection, String name, byte[] content) {
      return send(this, "POST", "/api/collections/" + collection + "/documents?name=" + encode(name), content);
    }

    long add(long collection, String name, String text) {
      return ok(upload(collection, name, text.getBytes(StandardCharsets.UTF_8))).get("id").asLong();
    }

    long collection(String name) {
      return ok(call("POST", "/api/collections", Map.of("name", name))).get("id").asLong();
    }

    JsonNode search(String question) {
      return ok(get("/api/search?q=" + encode(question)));
    }

    List<String> titles(String question) {
      return search(question).get("hits").valueStream().map(h -> h.get("title").asString()).toList();
    }

    JsonNode document(long id) {
      return ok(get("/api/documents/" + id));
    }

    /** Attend que tout ce qui a été déposé soit lu et trouvable. */
    void settled(long collection) {
      eventually(() -> ok(get("/api/collections/" + collection + "/documents")).get("items").valueStream().noneMatch(d -> List.of("PENDING", "INDEXING").contains(d.get("status").asString())));
    }
  }

  private static String encode(String text) {
    return URLEncoder.encode(text, StandardCharsets.UTF_8);
  }

  private static byte[] json(Object value) {
    return JSON.writeValueAsBytes(value);
  }

  private static Answer send(User user, String method, String path, byte[] body, String... headers) {
    var request = HttpRequest.newBuilder(URI.create("http://localhost:" + app.port() + path)).method(method, body == null ? BodyPublishers.noBody() : BodyPublishers.ofByteArray(body));
    if (user != null) request.header("Cookie", user.cookie);
    if (headers.length > 0) request.headers(headers);
    try {
      var response = HTTP.send(request.build(), BodyHandlers.ofByteArray());
      boolean json = response.headers().firstValue("Content-Type").orElse("").startsWith("application/json");
      return new Answer(response.statusCode(), JSON.readTree(json ? response.body() : "{}".getBytes()), response);
    } catch (IOException | InterruptedException e) {
      throw new IllegalStateException(e);
    }
  }

  private static JsonNode ok(Answer answer) {
    assertThat(answer.status).as(answer.body.toString()).isIn(200, 204);
    return answer.body;
  }

  private static void eventually(BooleanSupplier condition) {
    long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
    while (!condition.getAsBoolean()) {
      assertThat(System.nanoTime()).as("toujours pas").isLessThan(deadline);
      pause();
    }
  }

  private static void pause() {
    try {
      Thread.sleep(40);
    } catch (InterruptedException e) {
      throw new IllegalStateException(e);
    }
  }

  private static <T> List<T> together(int count, Callable<T> task) throws Exception {
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      var results = new ArrayList<T>();
      for (var future : pool.invokeAll(Collections.nCopies(count, task))) results.add(future.get());
      return results;
    }
  }

  private static byte[] zip(Map<String, String> entries) throws IOException {
    var bytes = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(bytes)) {
      for (var e : entries.entrySet()) {
        zip.putNextEntry(new ZipEntry(e.getKey()));
        zip.write(e.getValue().getBytes(StandardCharsets.UTF_8));
      }
    }
    return bytes.toByteArray();
  }

  private static byte[] demo(String name) throws IOException {
    try (var in = ApiTest.class.getResourceAsStream("/demo/" + name)) {
      return in.readAllBytes();
    }
  }

  @BeforeAll
  static void start() {
    database = new TestDatabase();
    config = database.config(data, 100_000);
    app = App.start(config);
  }

  @AfterAll
  static void stop() {
    app.close();
    database.close();
  }

  @BeforeEach
  void people() {
    anna = new User("anna");
    ben = new User("ben");
    home = anna.collection("Maison");
  }

  @Test
  void litLesFormatsCourants() throws IOException {
    for (var name : List.of("Bail_rue_Verte.pdf", "Etat_des_lieux.docx", "Avenant_2025.odt", "Notice_chaudiere.html", "Assurance_habitation.txt")) ok(anna.upload(home, name, demo(name)));
    ok(anna.upload(home, "vieux.txt", "Relevé écrit à la dérobée".getBytes("windows-1252")));
    ok(anna.upload(home, "diapos.bin", zip(Map.of("ppt/presentation.xml", "<p/>", "ppt/slides/slide10.xml", "<s xmlns:a='a'><a:p><a:t>dernière planche</a:t></a:p></s>", "ppt/slides/slide2.xml", "<s xmlns:a='a'><a:p><a:t>première planche</a:t></a:p></s>"))));
    anna.settled(home);

    // Titre et date viennent du fichier ; la page est celle du passage trouvé.
    var hit = anna.search("\"dépôt de garantie\"").get("hits").get(0);
    assertThat(hit.get("title").asString()).isEqualTo("Bail du 3 rue Verte");
    assertThat(hit.get("page").asInt()).isEqualTo(2);
    assertThat(hit.get("snippet").get("text").asString()).contains("dépôt de garantie");
    assertThat(hit.get("day").asString()).isEqualTo("2023-08-28");
    assertThat(anna.titles("joints baignoire")).containsExactly("État des lieux d'entrée");
    assertThat(anna.search("joints baignoire").get("hits").get(0).get("day").asString()).isEqualTo("2023-09-01");
    assertThat(anna.titles("garage supplément")).containsExactly("Avenant au bail : révision du loyer");
    assertThat(anna.titles("voyant clignote")).containsExactly("Notice de la chaudière");
    assertThat(anna.titles("font-family")).as("feuille de style ignorée").isEmpty();
    assertThat(anna.titles("franchise")).containsExactly("Assurance habitation");
    assertThat(anna.titles("dérobée")).containsExactly("vieux");
    assertThat(anna.search("planche").get("hits").get(0).get("snippet").get("text").asString()).startsWith("première planche");

    var all = anna.search("");
    assertThat(all.get("total").asInt()).isEqualTo(7);
    assertThat(all.get("types").valueStream().mapToInt(t -> t.get("count").asInt()).sum()).isEqualTo(7);
    assertThat(ok(anna.get("/api/search?q=loyer&type=PDF")).get("total").asInt()).isEqualTo(1);
    assertThat(ok(anna.get("/api/search?q=&year=2023")).get("total").asInt()).isEqualTo(2);
    assertThat(anna.get("/api/search?q=&year=x").status).isEqualTo(422);
    assertThat(anna.search("le la les").get("total").asInt()).isZero();
  }

  /** Aucun de ces fichiers ne doit gêner le service ; chacun reçoit une explication. */
  @Test
  void surviteAuxFichiersPieges() throws IOException {
    var secret = data.resolve("secret.txt");
    Files.writeString(secret, "motdepassesecret");
    var bomb = zip(Map.of("word/document.xml", "<w>" + " ".repeat(150_000_000) + "<t>texte</t></w>"));
    assertThat(bomb.length).isLessThan(500_000);
    var locked = new ByteArrayOutputStream();
    try (var pdf = new PDDocument()) {
      pdf.addPage(new PDPage());
      pdf.protect(new StandardProtectionPolicy("a", "b", new AccessPermission()));
      pdf.save(locked);
    }
    var scan = new ByteArrayOutputStream();
    try (var pdf = new PDDocument()) {
      pdf.addPage(new PDPage());
      pdf.save(scan);
    }
    var cut = java.util.Arrays.copyOf(demo("Etat_des_lieux.docx"), 9_000);
    var expected = Map.of(
        "bombe.docx", new Object[] {bomb, "FAILED"},
        "externe.docx", new Object[] {zip(Map.of("word/document.xml", "<!DOCTYPE t [<!ENTITY x SYSTEM \"" + secret.toUri() + "\">]><w><t>avant &x; après</t></w>")), "FAILED"},
        "verrou.pdf", new Object[] {locked.toByteArray(), "FAILED"},
        "coupe.docx", new Object[] {cut, "FAILED"},
        "faux.pdf", new Object[] {"%PDF-1.7 n'importe quoi".getBytes(StandardCharsets.UTF_8), "FAILED"},
        "programme.exe", new Object[] {new byte[] {'M', 'Z', 0, 1, 2}, "FAILED"},
        "scan.pdf", new Object[] {scan.toByteArray(), "READY"});
    for (var e : expected.entrySet()) ok(anna.upload(home, e.getKey(), (byte[]) e.getValue()[0]));
    long good = anna.add(home, "bon.txt", "Un document tout à fait lisible");
    anna.settled(home);
    var items = ok(anna.get("/api/collections/" + home + "/documents")).get("items");
    for (var d : items) {
      if (d.get("id").asLong() == good) continue;
      assertThat(d.get("status").asString()).as("%s", d).isEqualTo(expected.get(d.get("fileName").asString())[1]);
      assertThat(d.get("note").asString()).as("%s", d).isNotBlank();
    }
    assertThat(anna.titles("lisible")).containsExactly("bon");
    assertThat(anna.search("motdepassesecret").get("total").asInt()).isZero();
    // Sans texte, un document reste trouvable par son titre ; un échec, lui, ne l'est pas.
    assertThat(anna.titles("scan")).containsExactly("scan");
    assertThat(anna.titles("verrou")).isEmpty();
    assertThat(anna.upload(home, "gros.txt", new byte[2_000_001]).status).isEqualTo(413);
    assertThat(anna.upload(home, "vide.txt", new byte[0]).message()).contains("vide");
    assertThat(anna.upload(home, "../../etc/x.txt", "y".getBytes()).body.get("fileName").asString()).isEqualTo("x.txt");
  }

  @Test
  void neMontreQueSesCollections() {
    long id = anna.add(home, "contrat.txt", "Clause confidentielle de licenciement");
    anna.settled(home);
    assertThat(ben.search("licenciement").get("total").asInt()).isZero();
    // Une faute de frappe ne révèle pas les mots des documents des autres.
    assertThat(anna.search("licenciemant").get("correction").asString()).isEqualTo("licenciement");
    assertThat(ben.search("licenciemant").get("correction").isNull()).isTrue();
    assertThat(ok(ben.get("/api/search?q=&collection=" + home)).get("total").asInt()).isZero();
    for (var path : List.of("/api/documents/" + id, "/api/documents/" + id + "/file", "/api/documents/" + id + "/text", "/api/documents/" + id + "/similar", "/api/collections/" + home + "/documents", "/api/collections/" + home + "/members", "/api/documents/x")) assertThat(ben.get(path).status).as(path).isEqualTo(404);
    assertThat(ben.upload(home, "x.txt", "x".getBytes()).status).isEqualTo(404);
    assertThat(send(null, "GET", "/api/search?q=x", null).status).isEqualTo(401);

    ok(anna.call("PUT", "/api/collections/" + home + "/members", Map.of("email", ben.email, "role", "READER")));
    assertThat(ben.titles("licenciement")).containsExactly("contrat");
    assertThat(ben.call("DELETE", "/api/documents/" + id, null).status).isEqualTo(403);
    assertThat(ben.upload(home, "x.txt", "x".getBytes()).status).isEqualTo(403);
    assertThat(ben.call("DELETE", "/api/collections/" + home, null).status).isEqualTo(403);
    ok(anna.call("PUT", "/api/collections/" + home + "/members", Map.of("email", ben.email, "role", "EDITOR")));
    ok(ben.upload(home, "x.txt", "ajout de ben".getBytes()));
    assertThat(ben.call("PUT", "/api/collections/" + home + "/members", Map.of("email", ben.email, "role", "OWNER")).status).isEqualTo(422);
    long benId = ok(anna.get("/api/collections/" + home + "/members")).get(1).get("id").asLong();
    ok(anna.call("DELETE", "/api/collections/" + home + "/members/" + benId, null));
    assertThat(ben.titles("licenciement")).as("retrait immédiat").isEmpty();
    long annaId = ok(anna.get("/api/session")).get("id").asLong();
    assertThat(anna.call("DELETE", "/api/collections/" + home + "/members/" + annaId, null).status).isEqualTo(422);
  }

  @Test
  void sertLesFichiersSansDanger() throws IOException {
    var page = "<!doctype html><title>Page</title><script>alert(1)</script>corps".getBytes();
    long id = ok(anna.upload(home, "pièce \"jointe\".html", page)).get("id").asLong();
    long pdf = ok(anna.upload(home, "eau.pdf", demo("Facture_eau.pdf"))).get("id").asLong();
    anna.settled(home);
    var html = anna.get("/api/documents/" + id + "/file").raw;
    assertThat(html.body()).isEqualTo(page);
    assertThat(html.headers().firstValue("Content-Type")).contains("application/octet-stream");
    assertThat(html.headers().firstValue("Content-Disposition").orElseThrow()).startsWith("attachment").contains("pi%C3%A8ce%20%22jointe%22.html");
    assertThat(html.headers().firstValue("X-Content-Type-Options")).contains("nosniff");
    var shown = anna.get("/api/documents/" + pdf + "/file").raw;
    assertThat(shown.headers().firstValue("Content-Disposition").orElseThrow()).startsWith("inline");
    assertThat(shown.body()).isEqualTo(demo("Facture_eau.pdf"));
    assertThat(send(anna, "POST", "/api/collections", json(Map.of("name", "x")), "Origin", "https://ailleurs.test").status).isEqualTo(403);
    assertThat(send(anna, "POST", "/api/collections", json(Map.of("name", "x")), "Origin", "http://localhost:" + app.port()).status).isEqualTo(200);
    assertThat(send(anna, "POST", "/api/collections", "{".getBytes()).status).isEqualTo(400);
    assertThat(send(anna, "POST", "/api/collections", new byte[200_000]).status).isEqualTo(413);
  }

  @Test
  void refuseLesDoublonsMemeSimultanes() throws Exception {
    var statuses = together(8, () -> anna.upload(home, "double.txt", "le même contenu".getBytes()).status);
    assertThat(statuses).filteredOn(s -> s == 200).hasSize(1);
    assertThat(statuses).filteredOn(s -> s == 409).hasSize(7);
    assertThat(anna.upload(home, "autre nom.txt", "le même contenu".getBytes()).message()).contains("« double »");
    ok(anna.upload(anna.collection("Autre"), "double.txt", "le même contenu".getBytes()));
    try (var files = Files.list(data.resolve("fichiers"))) {
      assertThat(files.filter(f -> f.getFileName().toString().startsWith("envoi-"))).isEmpty();
    }
  }

  @Test
  void suitLesModificationsEtLesSuppressions() {
    long id = anna.add(home, "note_de_frais.txt", "Taxi et repas");
    anna.settled(home);
    assertThat(anna.titles("frais")).containsExactly("note de frais");
    ok(anna.call("PATCH", "/api/documents/" + id, Map.of("title", "Déplacement à Lyon", "day", "2024-05-02")));
    anna.settled(home);
    assertThat(anna.titles("frais")).isEmpty();
    assertThat(ok(anna.get("/api/search?q=lyon&year=2024")).get("total").asInt()).isEqualTo(1);
    assertThat(anna.call("PATCH", "/api/documents/" + id, Map.of("title", "x", "day", "2024-13-02")).message()).contains("Date");
    ok(anna.call("DELETE", "/api/documents/" + id, null));
    assertThat(anna.search("taxi").get("hits")).as("jamais montré, même avant la mise à jour de l'index").isEmpty();
    eventually(() -> anna.search("taxi").get("total").asInt() == 0);

    anna.add(home, "a.txt", "taxi");
    anna.settled(home);
    ok(anna.call("DELETE", "/api/collections/" + home, null));
    long other = anna.collection("Reste");
    anna.add(other, "b.txt", "autre");
    anna.settled(other);
    assertThat(anna.search("").get("total").asInt()).isEqualTo(1);
  }

  @Test
  void surligneLeTexteEtTrouveLesDocumentsProches() throws IOException {
    long lease = ok(anna.upload(home, "bail.pdf", demo("Bail_rue_Verte.pdf"))).get("id").asLong();
    ok(anna.upload(home, "avenant.odt", demo("Avenant_2025.odt")));
    ok(anna.upload(home, "notice.html", demo("Notice_chaudiere.html")));
    anna.settled(home);
    var pages = ok(anna.get("/api/documents/" + lease + "/text?q=loyer"));
    assertThat(pages).hasSize(3);
    assertThat(pages.get(0).get("marks")).isEmpty();
    var second = pages.get(1);
    assertThat(second.get("marks")).hasSizeGreaterThan(2);
    for (var m : second.get("marks")) assertThat(second.get("text").asString().substring(m.get("start").asInt(), m.get("end").asInt())).matches("(?i)loyers?");
    assertThat(second.get("text").asString()).as("phrase coupée en fin de ligne").contains("Il est restitué dans le mois qui suit");
    assertThat(ok(anna.get("/api/documents/" + lease + "/similar")).get(0).get("title").asString()).startsWith("Avenant");
  }

  // Arrêts et pannes

  @Test
  void reprendApresUnArretEtReconstruitUnIndexPerdu() throws IOException {
    anna.add(home, "un.txt", "premier texte");
    anna.settled(home);
    long late = anna.add(home, "deux.txt", "second texte");
    // Arrêt sans attendre que le deuxième soit lu.
    app.close();
    app = App.start(config);
    anna.settled(home);
    assertThat(anna.titles("texte")).containsExactlyInAnyOrder("un", "deux");
    assertThat(anna.document(late).get("status").asString()).isEqualTo("READY");

    var folder = data.resolve("index");
    for (var damage : List.of("effacé", "abîmé", "ancien")) {
      app.close();
      if (damage.equals("ancien")) {
        // Une vieille sauvegarde de l'index remise en place : elle ignore le dernier document.
        var saved = data.resolve("sauvegarde");
        copy(folder, saved);
        app = App.start(config);
        anna.add(home, "trois.txt", "troisième texte");
        anna.settled(home);
        app.close();
        empty(folder);
        copy(saved, folder);
      } else if (damage.equals("effacé")) {
        empty(folder);
      } else {
        try (var files = Files.list(folder)) {
          var segment = files.filter(f -> f.getFileName().toString().startsWith("segment")).findFirst().orElseThrow();
          var bytes = Files.readAllBytes(segment);
          bytes[bytes.length / 2] ^= 1;
          Files.write(segment, bytes);
        }
      }
      app = App.start(config);
      anna.settled(home);
      assertThat(anna.titles("texte")).as(damage).hasSize(damage.equals("ancien") ? 3 : 2);
    }
  }

  /** Une ancienne sauvegarde de la base, face à un index plus récent. */
  @Test
  void reindexeUneBaseRestauree() throws Exception {
    anna.add(home, "actuel.txt", "contenu");
    anna.settled(home);
    app.close();
    try (var connection = java.sql.DriverManager.getConnection(config.databaseUrl(), config.databaseUser(), config.databasePassword()); var statement = connection.createStatement()) {
      statement.execute("SET session_replication_role = replica"); // une restauration ne déclenche rien
      statement.executeUpdate("UPDATE document SET title = 'ancien' WHERE collection_id = " + home);
      statement.executeUpdate("UPDATE index_state SET generation = generation - 3");
    }
    app = App.start(config);
    anna.settled(home);
    assertThat(anna.titles("titre:ancien")).containsExactly("ancien");
    assertThat(anna.titles("titre:actuel")).isEmpty();
  }

  private static void empty(Path folder) throws IOException {
    try (var files = Files.list(folder)) {
      for (var file : files.toList()) Files.delete(file);
    }
  }

  private static void copy(Path from, Path to) throws IOException {
    Files.createDirectories(to);
    try (var files = Files.list(from)) {
      for (var file : files.toList()) Files.copy(file, to.resolve(file.getFileName()));
    }
  }

  @Test
  void unEnvoiCoupeNeLaisseRien() throws Exception {
    try (var socket = new Socket("localhost", app.port())) {
      socket.getOutputStream().write(("POST /api/collections/" + home + "/documents?name=coupe.txt HTTP/1.1\r\nHost: localhost\r\nCookie: " + anna.cookie + "\r\nContent-Length: 100000\r\n\r\ndebut").getBytes());
      socket.getOutputStream().flush();
      Thread.sleep(300);
    }
    eventually(() -> {
      try (var files = Files.list(data.resolve("fichiers"))) {
        return files.noneMatch(f -> f.getFileName().toString().startsWith("envoi-"));
      } catch (IOException e) {
        throw new IllegalStateException(e);
      }
    });
    assertThat(ok(anna.get("/api/collections/" + home + "/documents")).get("total").asInt()).isZero();
  }
}
