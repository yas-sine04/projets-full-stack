package fr.folio;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micronaut.context.ApplicationContext;
import io.micronaut.runtime.server.EmbeddedServer;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** L'application entière sur un vrai PostgreSQL. */
class ApiTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final HttpClient HTTP = HttpClient.newHttpClient();
  private static TestDatabase database;
  private static EmbeddedServer server;
  private static int serial;
  private User anna;
  private long book;
  private long year;

  record Answer(int status, JsonNode body, HttpResponse<byte[]> raw) {
    String message() {
      return body.path("message").asText();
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
  }

  private static byte[] json(Object value) {
    try {
      return JSON.writeValueAsBytes(value);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  private static Answer send(User user, String method, String path, byte[] body, String... headers) {
    var request = HttpRequest.newBuilder(URI.create("http://localhost:" + server.getPort() + path)).method(method, body == null ? BodyPublishers.noBody() : BodyPublishers.ofByteArray(body));
    if (body != null) request.setHeader("Content-Type", path.endsWith("/statements") ? "application/octet-stream" : "application/json");
    if (user != null) request.header("Cookie", user.cookie);
    if (headers.length > 0) request.headers(headers);
    try {
      var response = HTTP.send(request.build(), BodyHandlers.ofByteArray());
      boolean json = response.headers().firstValue("Content-Type").orElse("").startsWith("application/json") && response.body().length > 0;
      return new Answer(response.statusCode(), JSON.readTree(json ? response.body() : "{}".getBytes()), response);
    } catch (IOException | InterruptedException e) {
      throw new IllegalStateException(e);
    }
  }

  private static JsonNode ok(Answer answer) {
    assertThat(answer.status).as(answer.body.toString()).isEqualTo(200);
    return answer.body;
  }

  private static <T> List<T> together(int count, Callable<T> task) throws Exception {
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      var results = new ArrayList<T>();
      for (var future : pool.invokeAll(java.util.Collections.nCopies(count, task))) results.add(future.get());
      return results;
    }
  }

  private static Map<String, Object> line(String account, long debit, long credit) {
    return Map.of("account", account, "label", "", "debit", debit, "credit", credit);
  }

  private static Map<String, Object> draft(String day, String piece, String label, List<Map<String, Object>> lines) {
    return Map.of("journal", "OD", "day", day, "piece", piece, "label", label, "lines", lines);
  }

  private String api(String path) {
    return "/api/books/" + book + path;
  }

  private String inYear(String path) {
    return api("/years/" + year + path);
  }

  private long add(String day, String piece, String label, String debit, String credit, long amount) {
    return ok(anna.call("POST", api("/entries"), draft(day, piece, label, List.of(line(debit, amount, 0), line(credit, 0, amount))))).get("id").asLong();
  }

  private long post(String day, String piece, String label, String debit, String credit, long amount) {
    long id = add(day, piece, label, debit, credit, amount);
    ok(anna.call("POST", inYear("/post"), Map.of("ids", List.of(id))));
    return id;
  }

  private long balance(String number) {
    return ok(anna.get(inYear("/reports"))).get("totals").valueStream().filter(t -> t.get("number").asText().equals(number)).mapToLong(t -> t.get("debit").asLong() - t.get("credit").asLong()).sum();
  }

  private static int sql(String sql, Object... params) throws SQLException {
    try (var connection = DriverManager.getConnection(database.url(), database.user[0], database.user[1]); var statement = connection.prepareStatement(sql)) {
      for (int i = 0; i < params.length; i++) statement.setObject(i + 1, params[i]);
      return statement.executeUpdate();
    }
  }

  @BeforeAll
  static void start() {
    database = new TestDatabase();
    server = ApplicationContext.run(EmbeddedServer.class, Map.of("micronaut.server.port", "-1", "datasources.default.url", database.url(), "datasources.default.username", database.user[0], "datasources.default.password", database.user[1], "folio.password-iterations", "1000", "folio.attempts-per-minute", "100000"));
  }

  @AfterAll
  static void stop() {
    server.close();
    database.close();
  }

  @BeforeEach
  void open() {
    anna = new User("anna");
    book = ok(anna.call("POST", "/api/books", Map.of("name", "Atelier", "siren", "732 829 320", "starts", "2025-01-01", "ends", "2025-12-31"))).get("id").asLong();
    year = ok(anna.get(api(""))).get("years").get(0).get("id").asLong();
  }

  // Écritures

  @Test
  void unBrouillonSeCorrigePuisSeFige() {
    long id = ok(anna.call("POST", api("/entries"), draft("2025-02-03", "FA-1", "Vente", List.of(line("411", 12_000, 0), line("706", 0, 10_000))))).get("id").asLong();
    var refused = anna.call("POST", inYear("/post"), Map.of("ids", List.of(id)));
    assertThat(refused.status).isEqualTo(422);
    assertThat(refused.message()).contains("n'est pas équilibrée").contains("120,00").contains("100,00");

    var better = new java.util.HashMap<>(draft("2025-02-03", "FA-1", "Vente", List.of(line("411", 12_000, 0), line("706", 0, 10_000), line("44571", 0, 2_000))));
    better.put("version", 1);
    ok(anna.call("PUT", api("/entries/" + id), better));
    assertThat(anna.call("PUT", api("/entries/" + id), better).status).as("version dépassée").isEqualTo(409);
    ok(anna.call("POST", inYear("/post"), Map.of("ids", List.of(id))));
    var posted = ok(anna.get(api("/entries/" + id)));
    assertThat(posted.get("number").asInt()).isEqualTo(1);
    better.put("version", 2);
    assertThat(anna.call("PUT", api("/entries/" + id), better).message()).contains("validée");
    assertThat(anna.call("DELETE", api("/entries/" + id), null).status).isEqualTo(409);

    assertThat(anna.call("POST", api("/entries/" + id + "/reverse"), Map.of("day", "2025-02-01")).message()).contains("avant");
    var inverse = ok(anna.call("POST", api("/entries/" + id + "/reverse"), Map.of("day", "2025-02-10")));
    assertThat(inverse.get("number").asInt()).isEqualTo(2);
    assertThat(anna.call("POST", api("/entries/" + id + "/reverse"), Map.of("day", "2025-02-10")).status).isEqualTo(409);
    assertThat(balance("411")).isZero();
    assertThat(ok(anna.get(inYear("/check"))).get("checked").asInt()).isEqualTo(2);
  }

  @Test
  void refuseLesSaisiesImpossibles() {
    assertThat(anna.call("POST", api("/entries"), draft("2024-02-03", "", "x", List.of(line("411", 1, 0)))).message()).contains("Aucun exercice");
    assertThat(anna.call("POST", api("/entries"), draft("2025-02-03", "", "x", List.of(line("999", 1, 0)))).message()).contains("compte 999");
    for (var bad : List.of(line("411", 1, 1), line("411", 0, 0), line("411", -5, 0), line("411", Long.MAX_VALUE, 0))) assertThat(anna.call("POST", api("/entries"), draft("2025-02-03", "", "x", List.of(bad))).status).isEqualTo(422);
    assertThat(send(anna, "POST", api("/entries"), "{".getBytes()).status).isEqualTo(400);
    assertThat(send(anna, "POST", api("/entries"), "{\"day\":\"2025-02-31\"}".getBytes()).status).isEqualTo(400);
    assertThat(anna.call("POST", api("/entries"), Map.of("label", "x")).status).isEqualTo(422);
    assertThat(anna.call("POST", api("/accounts"), Map.of("number", "8", "name", "x")).status).isEqualTo(422);
    assertThat(anna.call("POST", api("/accounts"), Map.of("number", "512", "name", "x")).status).isEqualTo(409);
    assertThat(anna.call("PATCH", api(""), Map.of("name", "x", "siren", "123456789")).message()).contains("SIREN");
  }

  /** Une réponse perdue fait renvoyer la même demande. */
  @Test
  void uneDemandeRepeteeNeCreeQuUneEcriture() throws Exception {
    var body = new java.util.HashMap<>(draft("2025-02-03", "", "Une fois", List.of(line("512", 5, 0))));
    body.put("key", "0c4f2f0e-7f3a-4f5e-9c39-0a4c1b6b7a11");
    var ids = together(6, () -> ok(anna.call("POST", api("/entries"), body)).get("id").asLong());
    assertThat(ids.stream().distinct()).hasSize(1);
  }

  @Test
  void lesNumerosSeSuiventMemeEnsemble() throws Exception {
    var ids = new java.util.concurrent.ConcurrentLinkedQueue<Long>();
    for (int i = 0; i < 60; i++) ids.add(add("2025-03-0" + (1 + i % 9), "", "n" + i, "512", "706", 100 + i));
    var statuses = together(20, () -> anna.call("POST", inYear("/post"), Map.of("ids", List.of(ids.poll(), ids.poll(), ids.poll()))).status);
    assertThat(statuses).containsOnly(200);
    var numbers = new ArrayList<Integer>();
    for (int page = 1; page <= 2; page++) ok(anna.get(inYear("/entries?page=" + page))).get("items").forEach(e -> numbers.add(e.get("number").asInt()));
    assertThat(numbers).containsExactlyInAnyOrderElementsOf(IntStream.rangeClosed(1, 60).boxed().toList());
    var check = ok(anna.get(inYear("/check")));
    assertThat(check.get("broken").isNull()).isTrue();
    assertThat(check.get("fingerprint").asText()).hasSize(64);
    // La même écriture validée par plusieurs personnes ne l'est qu'une fois.
    long one = add("2025-04-01", "", "seule", "512", "706", 1);
    assertThat(together(6, () -> anna.call("POST", inYear("/post"), Map.of("ids", List.of(one))).status)).filteredOn(s -> s == 200).hasSize(1);
  }

  @Test
  void retrouveUneEcriture() {
    post("2025-02-03", "FA-77", "Vente 100% bois", "411", "706", 123_450);
    add("2025-02-04", "", "Brouillon", "512", "706", 5);
    for (var q : List.of("fa-77", "100%25 bois", "1234.5", "1234,50", "411", "1")) assertThat(ok(anna.get(inYear("/entries?status=POSTED&q=" + q.replace(" ", "%20")))).get("total").asInt()).as(q).isEqualTo(1);
    assertThat(ok(anna.get(inYear("/entries?q=" + URLEncoder.encode("%", StandardCharsets.UTF_8)))).get("total").asInt()).isEqualTo(1);
    assertThat(ok(anna.get(inYear("/entries?journal=VE"))).get("total").asInt()).isZero();
  }

  // Règles tenues par la base

  /** Même un accès direct à la base ne permet pas ces modifications. */
  @Test
  void laBaseRefuseDeTricher() {
    long id = post("2025-02-03", "", "Validée", "512", "706", 1_000);
    long loose = add("2025-02-04", "", "Brouillon", "512", "706", 1_000);
    for (var sql : List.of(
        "UPDATE entry SET label = 'x' WHERE id = " + id,
        "DELETE FROM entry WHERE id = " + id,
        "UPDATE line SET debit = 5 WHERE debit > 0 AND entry_id = " + id,
        "DELETE FROM line WHERE entry_id = " + id,
        "INSERT INTO line (book_id, entry_id, position, account_id, debit, credit) SELECT book_id, entry_id, 9, account_id, 1, 0 FROM line WHERE entry_id = " + id,
        "UPDATE line SET entry_id = " + id + ", position = 9 WHERE entry_id = " + loose,
        "UPDATE entry SET status = 'POSTED', number = 9, posted_at = now(), hash = '' WHERE id = " + loose,
        "UPDATE entry SET day = '2026-05-01' WHERE id = " + loose,
        "UPDATE fiscal_year SET ends = '2025-06-30' WHERE id = " + year,
        "INSERT INTO fiscal_year (book_id, starts, ends) VALUES (" + book + ", '2025-06-01', '2026-05-31')",
        "UPDATE ledger_account SET number = '513' WHERE number = '512' AND book_id = " + book,
        "INSERT INTO entry (book_id, year_id, journal, day, piece, label, status, number, posted_at, hash) VALUES (" + book + ", " + year + ", 'OD', '2025-01-01', '', 'x', 'POSTED', 2, now(), '')")) {
      assertThatThrownBy(() -> sql(sql)).as(sql).isInstanceOf(SQLException.class);
    }
    assertThatThrownBy(() -> {
      sql("UPDATE line SET credit = 999 WHERE credit > 0 AND entry_id = ?", loose);
      sql("UPDATE entry SET status = 'POSTED', number = 2, posted_at = now(), hash = '' WHERE id = ?", loose);
    }).hasMessageContaining("non équilibrée");
  }

  /** Un administrateur qui désactive ces règles est trahi par les empreintes. */
  @Test
  void leControleTrouveLaFalsification() throws SQLException {
    var ids = new ArrayList<Long>();
    for (int i = 0; i < 6; i++) ids.add(post("2025-02-0" + (i + 1), "", "e" + i, "512", "706", 1_000));
    record Fraud(String sql, String undo, int broken) {}
    for (var fraud : List.of(
        new Fraud("UPDATE line SET debit = debit * 9, credit = credit * 9 WHERE entry_id = " + ids.get(2), "UPDATE line SET debit = debit / 9, credit = credit / 9 WHERE entry_id = " + ids.get(2), 3),
        new Fraud("UPDATE entry SET day = day + 1 WHERE id = " + ids.get(4), "UPDATE entry SET day = day - 1 WHERE id = " + ids.get(4), 5),
        new Fraud("WITH l AS (DELETE FROM line WHERE entry_id = " + ids.get(5) + ") DELETE FROM entry WHERE id = " + ids.get(5), "SELECT 1", 6))) {
      cheat(fraud.sql);
      assertThat(ok(anna.get(inYear("/check"))).get("broken").asInt()).isEqualTo(fraud.broken);
      if (!fraud.undo.startsWith("SELECT")) {
        cheat(fraud.undo);
        assertThat(ok(anna.get(inYear("/check"))).get("broken").isNull()).isTrue();
      }
    }
  }

  private static void cheat(String sql) throws SQLException {
    try (var connection = DriverManager.getConnection(database.url(), database.user[0], database.user[1]); var statement = connection.createStatement()) {
      statement.execute("SET session_replication_role = replica");
      statement.executeUpdate(sql);
    }
  }

  // Lettrage

  @Test
  void lettreFacturesEtReglements() {
    post("2025-02-03", "FA-1", "Facture", "411", "706", 1_000);
    post("2025-02-04", "FA-2", "Facture", "411", "706", 2_000);
    post("2025-02-09", "", "Paiement des deux", "512", "411", 3_000);
    post("2025-02-10", "FA-3", "Facture", "411", "706", 500);
    var detail = ok(anna.get(inYear("/ledger/411")));
    assertThat(detail.get("suggestions")).hasSize(1);
    assertThat(detail.get("rows").get(3).get("balance").asLong()).isEqualTo(500);
    var groups = Map.of("groups", detail.get("suggestions"));
    ok(anna.call("POST", inYear("/ledger/411/letters"), groups));
    assertThat(anna.call("POST", inYear("/ledger/411/letters"), groups).status).isEqualTo(409);
    long fourth = detail.get("rows").get(3).get("id").asLong();
    assertThat(anna.call("POST", inYear("/ledger/411/letters"), Map.of("groups", List.of(List.of(fourth, detail.get("rows").get(0).get("id").asLong())))).status).isEqualTo(409);
    ok(anna.call("DELETE", inYear("/ledger/411/letters/A"), null));
    assertThat(anna.call("POST", inYear("/ledger/411/letters"), Map.of("groups", List.of(List.of(fourth, detail.get("rows").get(0).get("id").asLong())))).message()).contains("il reste 15,00");
    assertThat(ok(anna.get(inYear("/check"))).get("broken").isNull()).as("le lettrage ne touche pas aux écritures").isTrue();
  }

  // Clôture

  @Test
  void clotureEtReporteLesSoldes() {
    post("2025-01-02", "", "Apport", "512", "101", 500_000);
    post("2025-02-03", "FA-1", "Facture réglée", "411", "706", 100_000);
    post("2025-02-20", "", "Règlement", "512", "411", 100_000);
    post("2025-11-03", "FA-2", "Facture en attente", "411", "706", 40_000);
    post("2025-12-03", "", "Loyer", "613", "512", 60_000);
    ok(anna.call("POST", inYear("/ledger/411/letters"), Map.of("groups", ok(anna.get(inYear("/ledger/411"))).get("suggestions"))));
    long loose = add("2025-12-04", "", "Oubliée", "613", "512", 1);
    assertThat(anna.call("POST", inYear("/close"), null).message()).contains("Il reste un brouillon");
    ok(anna.call("DELETE", api("/entries/" + loose), null));
    var before = ok(anna.get(inYear("/reports"))).get("report");
    assertThat(before.get("result").asLong()).isEqualTo(80_000);
    ok(anna.call("POST", inYear("/close"), null));
    assertThat(anna.call("POST", inYear("/close"), null).status).isEqualTo(409);
    assertThat(anna.call("POST", api("/entries"), draft("2025-05-01", "", "Trop tard", List.of(line("512", 1, 0)))).message()).contains("clos");
    assertThatThrownBy(() -> sql("UPDATE fiscal_year SET closed_at = NULL WHERE id = ?", year)).isInstanceOf(SQLException.class);

    var years = ok(anna.get(api(""))).get("years");
    assertThat(years).hasSize(2);
    year = years.get(0).get("id").asLong();
    var after = ok(anna.get(inYear("/reports"))).get("report");
    assertThat(after.get("balanceTotal").asLong()).isEqualTo(before.get("balanceTotal").asLong());
    assertThat(after.get("result").asLong()).isZero();
    assertThat(balance("120")).isEqualTo(-80_000);
    // La facture en attente garde son nom : elle pourra être lettrée avec son règlement.
    var client = ok(anna.get(inYear("/ledger/411"))).get("rows");
    assertThat(client).hasSize(1);
    assertThat(client.get(0).get("label").asText()).isEqualTo("FA-2 Facture en attente");
  }

  /** Des années tirées au hasard : après chaque clôture, le bilan d'ouverture égale celui de fermeture. */
  @Test
  void leBilanSurvitAuxClotures() {
    var random = new Random(11);
    var accounts = List.of("101", "164", "2183", "28183", "310", "401", "411", "44566", "44571", "512", "530", "606", "6061", "641", "706", "707", "768");
    ok(anna.call("POST", api("/accounts"), Map.of("number", "606", "name", "Achats divers")));
    for (int y = 2025; y < 2029; y++) {
      var ids = new ArrayList<Long>();
      for (int i = 0; i < 25; i++) ids.add(add(y + "-0" + (1 + random.nextInt(9)) + "-15", "", "e" + i, accounts.get(random.nextInt(accounts.size())), accounts.get(random.nextInt(accounts.size())), 1 + random.nextInt(100_000)));
      ok(anna.call("POST", inYear("/post"), Map.of("ids", ids)));
      for (var tiers : List.of("401", "411")) {
        var groups = ok(anna.get(inYear("/ledger/" + tiers))).get("suggestions");
        ok(anna.call("POST", inYear("/ledger/" + tiers + "/letters"), Map.of("groups", groups)));
      }
      var before = ok(anna.get(inYear("/reports"))).get("report");
      ok(anna.call("POST", inYear("/close"), null));
      year = ok(anna.get(api(""))).get("years").get(0).get("id").asLong();
      var after = ok(anna.get(inYear("/reports"))).get("report");
      assertThat(after.get("assets")).isEqualTo(before.get("assets"));
      assertThat(after.get("balanceTotal").asLong()).isEqualTo(before.get("balanceTotal").asLong());
      assertThat(ok(anna.get(inYear("/check"))).get("broken").isNull()).isTrue();
    }
  }

  @Test
  void exporteLeFichierLegal() {
    post("2025-02-03", "", "Vente d'été", "411", "706", 1_000);
    add("2025-02-04", "", "Brouillon", "411", "706", 1);
    var raw = anna.get(inYear("/fec")).raw;
    assertThat(raw.headers().firstValue("Content-Disposition").orElseThrow()).contains("732829320FEC20251231.txt");
    var lines = new String(raw.body(), Charset.forName("ISO-8859-15")).split("\r\n");
    assertThat(lines).hasSize(3);
    assertThat(lines[1]).contains("\tVente d'été\t10,00\t0,00\t").contains("\tNC\t");
  }

  // Banque

  private JsonNode bank() {
    return ok(anna.get(api("/bank/512")));
  }

  private Answer load(String text) {
    return send(anna, "POST", api("/bank/512/statements"), text.getBytes(StandardCharsets.UTF_8));
  }

  @Test
  void rapprocheLaBanque() {
    post("2025-01-01", "", "Apport", "512", "101", 100_000);
    post("2025-02-03", "", "Loyer février", "613", "512", 50_000);
    post("2025-02-10", "", "Chèque Martin", "512", "706", 10_000);
    post("2025-02-10", "", "Chèque Duval", "512", "706", 7_000);
    post("2025-02-25", "", "Chèque pas encore débité", "615", "512", 3_000);
    var file = "Date;Libellé;Montant\n02/01/2025;VIR APPORT;1000,00\n05/02/2025;PRLV LOYER;-500,00\n12/02/2025;REMISE CHEQUES;170,00\n28/02/2025;FRAIS BANCAIRES FEVRIER;-8,50\n";
    assertThat(ok(load(file)).get("added").asInt()).isEqualTo(4);
    var again = ok(load(file + "01/03/2025;FRAIS BANCAIRES MARS;-8,50\n"));
    assertThat(again.get("added").asInt()).isEqualTo(1);
    assertThat(again.get("known").asInt()).isEqualTo(4);

    assertThat(ok(anna.call("POST", api("/bank/512/sure"), null)).get("matched").asInt()).isEqualTo(2);
    var state = bank();
    assertThat(state.get("waitingTotal").asInt()).isEqualTo(3);
    var deposit = state.get("waiting").get(0);
    assertThat(deposit.get("proposal")).hasSize(2);
    long line = deposit.get("line").get("id").asLong();
    var ids = deposit.get("proposal").valueStream().map(l -> l.get("id").asLong()).toList();
    assertThat(anna.call("PUT", api("/bank/512/lines/" + line + "/match"), Map.of("ids", List.of(ids.get(0)))).message()).contains("diffèrent");
    ok(anna.call("PUT", api("/bank/512/lines/" + line + "/match"), Map.of("ids", ids)));
    assertThat(anna.call("PUT", api("/bank/512/lines/" + line + "/match"), Map.of("ids", ids)).status).isEqualTo(409);

    long fee = bank().get("waiting").get(0).get("line").get("id").asLong();
    assertThat(anna.call("POST", api("/bank/512/lines/" + fee + "/entry"), draft("2025-02-28", "", "Frais", List.of(line("627", 800, 0), line("512", 0, 800)))).message()).contains("diffèrent de 0,50");
    ok(anna.call("POST", api("/bank/512/lines/" + fee + "/entry"), draft("2025-02-28", "", "Frais", List.of(line("627", 850, 0), line("512", 0, 850)))));
    state = bank();
    assertThat(state.get("waiting").get(0).get("account").asText()).as("se souvient du compte choisi").isEqualTo("627");
    assertThat(state.get("missing")).singleElement().satisfies(m -> assertThat(m.get("label").asText()).contains("pas encore"));
    // 1000 - 500 + 170 - 8,50 - 8,50
    assertThat(state.get("expected").asLong()).isEqualTo(65_300);
    assertThat(state.get("ledger").asLong() - state.get("onlyLedger").asLong() + state.get("onlyBank").asLong()).isEqualTo(65_300);
    ok(anna.call("DELETE", api("/bank/512/lines/" + line + "/match"), null));
    assertThat(bank().get("waitingTotal").asInt()).isEqualTo(2);
    assertThat(bank().get("expected").asLong()).isEqualTo(65_300);

    // Le chèque passe l'année suivante, après la clôture.
    ok(anna.call("POST", inYear("/close"), null));
    ok(load("Date;Libellé;Montant\n04/03/2025;CHEQUE 12;-30,00\n"));
    ok(anna.call("POST", api("/bank/512/sure"), null));
    assertThat(bank().get("missing").valueStream().filter(m -> m.get("label").asText().contains("pas encore"))).isEmpty();
    assertThat(bank().get("expected").asLong()).as("les reports ne comptent pas deux fois").isEqualTo(62_300);
  }

  @Test
  void uneEcritureAnnuleeNAttendPlusLaBanque() {
    long id = post("2025-02-03", "", "Erreur", "613", "512", 50_000);
    assertThat(bank().get("missingTotal").asInt()).isEqualTo(1);
    ok(anna.call("POST", api("/entries/" + id + "/reverse"), Map.of("day", "2025-02-03")));
    assertThat(bank().get("missingTotal").asInt()).isZero();
  }

  @Test
  void deuxPersonnesNePointentPasLaMemeLigne() throws Exception {
    post("2025-02-03", "", "Loyer", "613", "512", 50_000);
    ok(load("Date;Libellé;Montant\n05/02/2025;PRLV LOYER;-500,00\n"));
    var waiting = bank().get("waiting").get(0);
    var statuses = together(8, () -> anna.call("PUT", api("/bank/512/lines/" + waiting.get("line").get("id").asLong() + "/match"), Map.of("ids", List.of(waiting.get("proposal").get(0).get("id").asLong()))).status);
    assertThat(statuses).filteredOn(s -> s == 200).hasSize(1);
    assertThat(load("n'importe quoi").message()).contains("Colonnes introuvables");
    assertThat(anna.get(api("/bank/411")).status).isEqualTo(422);
  }

  // Droits

  @Test
  void chacunNeVoitQueSesComptabilites() {
    var ben = new User("ben");
    long id = post("2025-02-03", "", "Secret", "512", "706", 1);
    var body = draft("2025-02-03", "", "x", List.of(line("512", 1, 0)));
    for (var path : List.of("", "/members", "/entries/" + id, "/years/" + year + "/entries", "/years/" + year + "/reports", "/years/" + year + "/check", "/years/" + year + "/fec", "/years/" + year + "/ledger/512", "/bank/512")) assertThat(ben.get(api(path)).status).as(path).isEqualTo(404);
    assertThat(ben.call("POST", api("/entries"), body).status).isEqualTo(404);
    assertThat(send(null, "GET", api(""), null).status).isEqualTo(401);
    // L'exercice d'une autre comptabilité, atteint par la sienne.
    long own = ok(ben.call("POST", "/api/books", Map.of("name", "Ben", "starts", "2025-01-01", "ends", "2025-12-31"))).get("id").asLong();
    for (var path : List.of("reports", "check", "ledger/512")) assertThat(ben.get("/api/books/" + own + "/years/" + year + "/" + path).status).as(path).isEqualTo(404);
    assertThat(ben.get("/api/books/" + own + "/entries/" + id).status).isEqualTo(404);
    assertThat(ok(ben.get("/api/books/" + own + "/years/" + year + "/entries")).get("total").asInt()).isZero();

    ok(anna.call("PUT", api("/members"), Map.of("email", ben.email, "role", "READER")));
    assertThat(ok(ben.get(api("/entries/" + id))).get("label").asText()).isEqualTo("Secret");
    assertThat(ben.call("POST", api("/entries"), body).status).isEqualTo(403);
    ok(anna.call("PUT", api("/members"), Map.of("email", ben.email, "role", "EDITOR")));
    ok(ben.call("POST", api("/entries"), body));
    assertThat(ben.call("POST", inYear("/close"), null).status).isEqualTo(403);
    assertThat(ben.call("DELETE", api(""), null).status).isEqualTo(403);
    assertThat(anna.call("DELETE", api(""), null).message()).contains("doit être conservée");
    ok(ben.call("POST", "/api/books/" + own + "/entries", body));
    ok(ben.call("DELETE", "/api/books/" + own, null));
    assertThat(ok(ben.get("/api/books"))).hasSize(1);
  }

  @Test
  void refuseLesAutresSitesEtProtegeLesPages() {
    var body = json(Map.of("name", "x", "starts", "2025-01-01", "ends", "2025-12-31"));
    assertThat(send(anna, "POST", "/api/books", body, "Origin", "https://ailleurs.test").status).isEqualTo(403);
    assertThat(send(anna, "POST", "/api/books", body, "Sec-Fetch-Site", "cross-site").status).isEqualTo(403);
    assertThat(send(anna, "POST", "/api/books", body, "Origin", "http://localhost:" + server.getPort()).status).isEqualTo(200);
    assertThat(send(anna, "POST", api("/bank/512/statements"), new byte[6_000_000]).status).isEqualTo(413);
    var page = anna.get("/b/1/ecritures").raw;
    assertThat(page.statusCode()).isEqualTo(200);
    assertThat(page.headers().firstValue("Content-Type").orElseThrow()).startsWith("text/html");
    assertThat(page.headers().firstValue("Content-Security-Policy")).isPresent();
    assertThat(anna.get("/api/rien").status).isEqualTo(404);
    assertThat(anna.get("/assets/rien.js").status).isEqualTo(404);
    var cookie = send(null, "POST", "/api/session", json(Map.of("email", anna.email, "password", "mot-de-passe-solide"))).raw.headers().firstValue("Set-Cookie").orElseThrow();
    assertThat(cookie).containsIgnoringCase("HttpOnly").contains("SameSite=Lax");
    assertThat(send(null, "POST", "/api/session", json(Map.of("email", anna.email, "password", "non"))).status).isEqualTo(401);
  }
}
