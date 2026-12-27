package fr.enclume;

import static org.assertj.core.api.Assertions.assertThat;

import fr.enclume.git.GitStore;
import fr.enclume.git.Refs;
import fr.enclume.ticket.PullSync;
import java.io.IOException;
import java.net.URI;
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
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.PersonIdent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ContextConfiguration;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Toute l'application, sur un vrai PostgreSQL et avec la vraie commande git. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {"enclume.bcrypt-cost=4", "enclume.attempts-per-minute=100000", "enclume.lease-seconds=3", "enclume.data-dir=target/donnees-test"})
@ContextConfiguration(initializers = TestDatabase.class)
class ApiTest {
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String CI = """
      image: alpine
      jobs:
        un: {script: "true"}
        deux: {script: "true", needs: un}
      """;
  private static int serial;
  private final HttpClient http = HttpClient.newHttpClient();
  @LocalServerPort int port;
  @Autowired JdbcClient db;
  @Autowired GitStore git;
  @Autowired PullSync sync;
  @TempDir Path folder;
  private User anna;
  private User ben;
  private String repo;

  record Answer(int status, JsonNode body, HttpResponse<String> raw) {
    String code() {
      return body.path("code").asString();
    }

    String message() {
      return body.path("message").asString();
    }
  }

  private class User {
    final String name;
    final String cookie;
    final String token;

    User(String prefix) {
      name = prefix + ++serial;
      var answer = send(null, "POST", "/api/accounts", Map.of("username", name, "email", name + "@exemple.test", "name", prefix, "password", "mot-de-passe-solide"));
      cookie = answer.raw().headers().firstValue("Set-Cookie").orElseThrow().split(";")[0];
      token = post("/api/tokens", Map.of("name", "git", "canWrite", true)).body().get("token").asString();
    }

    Answer get(String path) {
      return send(this, "GET", path, null);
    }

    Answer post(String path, Object body) {
      return send(this, "POST", path, body);
    }

    Answer put(String path, Object body) {
      return send(this, "PUT", path, body);
    }

    String remote(String repo) {
      return "http://" + name + ":" + token + "@localhost:" + port + "/git/" + repo + ".git";
    }
  }

  private Answer send(User user, String method, String path, Object body, String... headers) {
    var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).method(method, body == null ? BodyPublishers.noBody() : BodyPublishers.ofString(JSON.writeValueAsString(body))).header("Content-Type", "application/json");
    if (user != null) request.header("Cookie", user.cookie);
    if (headers.length > 0) request.headers(headers);
    try {
      var response = http.send(request.build(), BodyHandlers.ofString());
      boolean json = response.headers().firstValue("Content-Type").orElse("").startsWith("application/json");
      return new Answer(response.statusCode(), JSON.readTree(json ? response.body() : "{}"), response);
    } catch (IOException | InterruptedException e) {
      throw new IllegalStateException(e);
    }
  }

  private static JsonNode ok(Answer answer) {
    assertThat(answer.status()).as(answer.raw().body()).isEqualTo(200);
    return answer.body();
  }

  private record Shell(int code, String output) {}

  private Shell run(Path where, String... command) {
    try {
      var builder = new ProcessBuilder(command).directory(where.toFile()).redirectErrorStream(true);
      builder.environment().putAll(Map.of("GIT_TERMINAL_PROMPT", "0", "GIT_AUTHOR_NAME", "Dev", "GIT_AUTHOR_EMAIL", "dev@exemple.test", "GIT_COMMITTER_NAME", "Dev", "GIT_COMMITTER_EMAIL", "dev@exemple.test", "GIT_CONFIG_GLOBAL", "/dev/null", "NO_PROXY", "localhost"));
      var process = builder.start();
      var output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
      return new Shell(process.waitFor(), output);
    } catch (IOException | InterruptedException e) {
      throw new IllegalStateException(e);
    }
  }

  private String git(Path where, String... arguments) {
    var command = new ArrayList<>(List.of("git"));
    command.addAll(List.of(arguments));
    var result = run(where, command.toArray(String[]::new));
    assertThat(result.code()).as("git " + String.join(" ", arguments) + "\n" + result.output()).isZero();
    return result.output().strip();
  }

  private String commit(Path where, String file, String text, String message) throws IOException {
    var path = where.resolve(file);
    Files.createDirectories(path.getParent());
    Files.writeString(path, text);
    git(where, "add", "-A");
    git(where, "commit", "-qm", message);
    return git(where, "rev-parse", "HEAD");
  }

  private Path clone(User user, String repo) {
    var target = folder.resolve("copie" + ++serial);
    git(folder, "clone", "-q", user.remote(repo), target.toString());
    git(target, "checkout", "-q", "-B", "main");
    return target;
  }

  private static void eventually(BooleanSupplier condition) {
    long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
    while (!condition.getAsBoolean()) {
      assertThat(System.nanoTime()).as("toujours pas").isLessThan(deadline);
      try {
        Thread.sleep(50);
      } catch (InterruptedException e) {
        throw new IllegalStateException(e);
      }
    }
  }

  private static <T> List<T> together(int count, Callable<T> task) throws Exception {
    try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
      var results = new ArrayList<T>();
      for (var future : pool.invokeAll(java.util.Collections.nCopies(count, task))) results.add(future.get());
      return results;
    }
  }

  private String api(String path) {
    return "/api/repos/" + repo + path;
  }

  @BeforeEach
  void setUp() {
    anna = new User("anna");
    ben = new User("ben");
    ok(anna.post("/api/repos", Map.of("name", "projet", "description", "Essai", "isPrivate", true)));
    repo = anna.name + "/projet";
  }

  private void join(User user, String role) {
    ok(anna.put(api("/members"), Map.of("username", user.name, "role", role)));
  }

  private int openPull(User user, String source, String title, String body) {
    return ok(user.post(api("/pulls"), Map.of("source", source, "target", "main", "title", title, "body", body))).get("number").asInt();
  }

  private String head(int pull) {
    return ok(anna.get(api("/pulls/" + pull))).get("head").asString();
  }

  private Answer merge(User user, int pull, String strategy) {
    return user.post(api("/pulls/" + pull + "/merge"), Map.of("strategy", strategy, "head", head(pull), "deleteSource", true));
  }

  private String state(int number) {
    return ok(anna.get(api("/tickets/" + number))).get("state").asString();
  }

  private List<String> blockers(int pull) {
    return ok(anna.get(api("/pulls/" + pull))).path("merge").path("blockers").valueStream().map(JsonNode::asString).toList();
  }

  // Git et droits

  @Test
  void envoieEtCloneAvecDeVraisDroits() throws Exception {
    var work = clone(anna, repo);
    commit(work, "src/été.txt", "bonjour\n", "Premier commit");
    git(work, "push", "-q", "origin", "main");
    git(clone(anna, repo), "cat-file", "-e", "HEAD:src/été.txt");

    // Privé : invisible pour les autres, par Git comme par l'API.
    assertThat(run(folder, "git", "ls-remote", ben.remote(repo)).output()).contains("not found");
    assertThat(run(folder, "git", "ls-remote", "http://localhost:" + port + "/git/" + repo + ".git").output()).contains("could not read Username");
    assertThat(run(folder, "git", "ls-remote", "http://" + anna.name + ":faux@localhost:" + port + "/git/" + repo + ".git").output()).contains("Authentication failed");
    assertThat(run(folder, "git", "ls-remote", "http://" + ben.name + ":" + anna.token + "@localhost:" + port + "/git/" + repo + ".git").code()).as("jeton d'une autre personne").isNotZero();
    assertThat(ben.get(api("")).status()).isEqualTo(404);
    assertThat(send(null, "GET", api("/tree?ref=main"), null).status()).isEqualTo(404);

    // Lecteur : clone, mais n'envoie pas.
    join(ben, "READ");
    var copy = clone(ben, repo);
    commit(copy, "x", "x", "Refusé");
    assertThat(run(copy, "git", "push", "origin", "main").output()).contains("403");
    assertThat(ben.post(api("/files"), Map.of("branch", "main", "path", "x", "text", "x", "message", "x")).code()).isEqualTo("FORBIDDEN");
    join(ben, "WRITE");
    git(copy, "push", "-q", "origin", "main");
    var readOnly = ok(ben.post("/api/tokens", Map.of("name", "lecture", "canWrite", false))).get("token").asString();
    var remote = "http://" + ben.name + ":" + readOnly + "@localhost:" + port + "/git/" + repo + ".git";
    git(folder, "ls-remote", remote);
    assertThat(run(copy, "git", "push", remote, "main:autre").output()).contains("403");
    assertThat(send(null, "POST", api("/tickets"), Map.of("title", "x"), "Authorization", "Bearer " + readOnly).code()).isEqualTo("READ_ONLY_TOKEN");
    assertThat(send(null, "GET", "/api/tokens", null, "Authorization", "Bearer " + readOnly).status()).isEqualTo(403);

    // Public : lecture sans compte, écriture toujours réservée.
    ok(send(anna, "PATCH", api(""), Map.of("isPrivate", false)));
    git(folder, "clone", "-q", "http://localhost:" + port + "/git/" + repo + ".git", "public");
    assertThat(ok(send(null, "GET", api("/tree?ref=main&path=src"), null)).at("/entries/0/name").asString()).isEqualTo("été.txt");
    assertThat(send(null, "POST", api("/tickets"), Map.of("title", "x")).code()).isEqualTo("UNAUTHENTICATED");
  }

  @Test
  void protegeLesReferences() throws Exception {
    var work = clone(anna, repo);
    commit(work, "a", "1", "Un");
    git(work, "push", "-q", "origin", "main", "main:sauvegarde", "main:été");
    git(work, "push", "-q", "origin", ":été");
    ok(anna.put(api("/protections"), Map.of("branch", "main", "approvals", 0, "requireCi", false)));
    commit(work, "a", "2", "Deux");
    assertThat(run(work, "git", "push", "origin", "main").output()).contains("branche protégée");
    assertThat(run(work, "git", "push", "-f", "origin", "main").output()).contains("branche protégée");
    assertThat(run(work, "git", "push", "origin", ":main").output()).contains("ne peut pas être supprimée");
    assertThat(run(work, "git", "push", "origin", "main:refs/pull/1/head").output()).contains("seules les branches");
    assertThat(run(work, "git", "push", "origin", "main:fonction").output()).contains("/" + repo + "/fusions/nouvelle?source=fonction");
    git(work, "push", "-q", "origin", ":sauvegarde");
    assertThat(anna.post(api("/files"), Map.of("branch", "main", "path", "b", "text", "x", "message", "x")).message()).contains("protégée");
    assertThat(ok(anna.get(api("/branches"))).get("branches").valueStream().map(b -> b.get("name").asString())).containsExactly("fonction", "main");
  }

  @Test
  void modifieEnLigneSansEcraserLeTravailDesAutres() {
    ok(anna.post(api("/files"), Map.of("branch", "main", "path", "docs/lisezmoi.md", "text", "# Un", "message", "Crée")));
    var blob = ok(anna.get(api("/file?ref=main&path=docs/lisezmoi.md"))).at("/file/blob").asString();
    ok(anna.post(api("/files"), Map.of("branch", "main", "path", "docs/lisezmoi.md", "blob", blob, "text", "# Deux", "message", "Modifie")));
    assertThat(anna.post(api("/files"), Map.of("branch", "main", "path", "docs/lisezmoi.md", "blob", blob, "text", "# Trois", "message", "Trop tard")).message()).contains("a changé depuis");
    assertThat(anna.post(api("/files"), Map.of("branch", "main", "path", "docs/lisezmoi.md", "text", "x", "message", "x")).message()).contains("existe déjà");
    assertThat(anna.post(api("/files"), Map.of("branch", "main", "path", "../x", "text", "x", "message", "x")).status()).isEqualTo(400);
    ok(anna.post(api("/files"), Map.of("branch", "main", "newBranch", "essai", "path", "page.html", "text", "<script>alert(1)</script>", "message", "Page")));
    var raw = send(anna, "GET", api("/raw?ref=essai&path=page.html"), null).raw();
    assertThat(raw.headers().firstValue("Content-Type")).contains("text/plain;charset=UTF-8");
    assertThat(raw.headers().firstValue("Content-Security-Policy").orElseThrow()).contains("sandbox");
    assertThat(ok(anna.get(api("/tree?ref=main&path=docs"))).get("readmeHtml").asString()).contains("<h1>Deux</h1>");
    // L'adresse e-mail du compte n'entre pas dans l'historique.
    assertThat(git(clone(anna, repo), "log", "--format=%ae")).doesNotContain(anna.name + "@exemple.test");
  }

  @Test
  void refuseUneEcritureVenueDUnAutreSite() {
    assertThat(send(anna, "POST", api("/tickets"), Map.of("title", "x"), "Origin", "https://ailleurs.test").code()).isEqualTo("CROSS_SITE");
    assertThat(send(anna, "POST", api("/tickets"), Map.of("title", "x"), "Sec-Fetch-Site", "cross-site").code()).isEqualTo("CROSS_SITE");
    ok(send(anna, "POST", api("/tickets"), Map.of("title", "x"), "Origin", "http://localhost:" + port));
  }

  // Demandes de fusion

  @Test
  void suitUneDemandeDeLOuvertureALaFusion() throws Exception {
    join(ben, "WRITE");
    var carl = new User("carl");
    var work = clone(anna, repo);
    commit(work, "liste.txt", "a\nb\nc\n", "Départ");
    git(work, "push", "-q", "origin", "main");
    ok(anna.put(api("/protections"), Map.of("branch", "main", "approvals", 1, "requireCi", true)));
    int bug = ok(anna.post(api("/tickets"), Map.of("title", "La liste s'arrête à c", "body", "Voir @" + ben.name))).get("number").asInt();
    assertThat(ok(ben.get("/api/notifications")).get(0).get("title").asString()).isEqualTo("La liste s'arrête à c");

    git(work, "checkout", "-q", "-b", "suite");
    commit(work, "liste.txt", "a\nb\nc\nd\n", "Ajoute d");
    git(work, "push", "-q", "origin", "suite");
    int pull = openPull(anna, "suite", "Continue la liste", "Corrige #" + bug);
    assertThat(anna.post(api("/pulls"), Map.of("source", "suite", "target", "main", "title", "x")).message()).contains("existe déjà");
    assertThat(blockers(pull)).containsExactly("Il manque 1 approbation sur le dernier commit.", "Un pipeline réussi est exigé, mais ce commit n'en a pas.");

    // Relecture : ni par soi-même, ni par quelqu'un d'extérieur, ni sur un commit dépassé.
    assertThat(anna.post(api("/pulls/" + pull + "/reviews"), Map.of("approve", true, "sha", head(pull))).status()).isEqualTo(403);
    assertThat(carl.post(api("/pulls/" + pull + "/reviews"), Map.of("approve", true, "sha", head(pull))).status()).isEqualTo(404);
    ok(ben.post(api("/pulls/" + pull + "/reviews"), Map.of("approve", true, "sha", head(pull))));
    assertThat(blockers(pull)).hasSize(1);
    var old = head(pull);
    commit(work, ".enclume.yml", CI, "Ajoute un pipeline");
    git(work, "push", "-q", "origin", "suite");
    assertThat(blockers(pull)).as("l'approbation ne vaut plus").containsExactly("Il manque 1 approbation sur le dernier commit.", "Le pipeline n'est pas terminé.");
    assertThat(ben.post(api("/pulls/" + pull + "/reviews"), Map.of("approve", true, "sha", old)).status()).isEqualTo(409);
    ok(ben.post(api("/pulls/" + pull + "/reviews"), Map.of("approve", false, "body", "Et le e ?", "sha", head(pull))));
    assertThat(blockers(pull)).contains("Des corrections sont demandées par " + ben.name + ".");
    ok(ben.post(api("/pulls/" + pull + "/reviews"), Map.of("approve", true, "sha", head(pull))));
    assertThat(merge(anna, pull, "MERGE").message()).contains("pipeline");

    var runner = new FakeRunner();
    runner.finish(runner.claim(), true);
    runner.finish(runner.claim(), true);
    assertThat(blockers(pull)).isEmpty();
    ok(merge(anna, pull, "MERGE"));
    assertThat(state(pull)).isEqualTo("MERGED");
    assertThat(state(bug)).as("ticket cité").isEqualTo("CLOSED");
    git(work, "fetch", "-q", "--prune", "origin");
    assertThat(git(work, "branch", "-r")).doesNotContain("origin/suite");
    assertThat(git(work, "log", "-1", "--format=%p %an", "origin/main")).matches("\\w+ \\w+ anna");
    git(work, "fetch", "-q", "origin", "refs/pull/" + pull + "/head");
    // Ce qui a été relu reste visible après la fusion.
    var changes = ok(anna.get(api("/pulls/" + pull + "/changes")));
    assertThat(changes.get("commits")).hasSize(2);
    assertThat(changes.at("/diff/added").asInt()).isEqualTo(5);
    assertThat(merge(anna, pull, "MERGE").message()).contains("n'est plus ouverte");
  }

  @Test
  void annonceLesConflitsEtReconnaitUneFusionFaiteAilleurs() throws Exception {
    var work = clone(anna, repo);
    commit(work, "f", "a\nb\nc\n", "Départ");
    git(work, "checkout", "-q", "-b", "gauche");
    commit(work, "f", "A\nb\nc\n", "Gauche");
    git(work, "checkout", "-q", "main");
    git(work, "checkout", "-q", "-b", "droite");
    commit(work, "f", "autre\nb\nc\n", "Droite");
    git(work, "push", "-q", "origin", "main", "gauche", "droite");
    int left = openPull(anna, "gauche", "Gauche", "");
    int right = openPull(anna, "droite", "Droite", "");
    ok(merge(anna, left, "SQUASH"));
    assertThat(state(left)).isEqualTo("MERGED");
    assertThat(ok(anna.get(api("/pulls/" + right))).at("/merge/conflicts/0").asString()).isEqualTo("f");
    assertThat(merge(anna, right, "MERGE").message()).contains("conflits");

    git(work, "fetch", "-q");
    assertThat(git(work, "log", "-1", "--format=%s", "origin/main")).isEqualTo("Gauche (#" + left + ")");
    git(work, "merge", "-q", "-X", "ours", "-m", "Réunit", "origin/main");
    git(work, "push", "-q", "origin", "HEAD:main");
    assertThat(state(right)).isEqualTo("MERGED");
    assertThat(ok(anna.get(api("/pulls/" + right + "/changes"))).at("/diff/files")).hasSize(1);
  }

  @Test
  void lesCommentairesSuiventLeurLigne() throws Exception {
    var work = clone(anna, repo);
    commit(work, "f", "a\nb\nc\nd\n", "Départ");
    git(work, "push", "-q", "origin", "main");
    git(work, "checkout", "-q", "-b", "suite");
    commit(work, "f", "a\nb\nC\nD\n", "Majuscules");
    git(work, "push", "-q", "origin", "suite");
    int pull = openPull(anna, "suite", "Majuscules", "");
    var view = ok(anna.get(api("/pulls/" + pull)));
    ok(anna.post(api("/pulls/" + pull + "/threads"), Map.of("path", "f", "oldSide", false, "line", 3, "sha", view.get("head").asString(), "body", "Pourquoi C ?")));
    ok(anna.post(api("/pulls/" + pull + "/threads"), Map.of("path", "f", "oldSide", false, "line", 4, "sha", view.get("head").asString(), "body", "Et D ?")));
    ok(anna.post(api("/pulls/" + pull + "/threads"), Map.of("path", "f", "oldSide", true, "line", 3, "sha", view.get("base").asString(), "body", "L'ancien c")));
    assertThat(anna.post(api("/pulls/" + pull + "/threads"), Map.of("path", "f", "oldSide", false, "line", 40, "sha", view.get("head").asString(), "body", "x")).status()).isEqualTo(404);
    commit(work, "f", "zéro\na\nb\nC\nautre\n", "Déplace");
    git(work, "push", "-q", "origin", "suite");
    var threads = ok(anna.get(api("/pulls/" + pull + "/threads")));
    assertThat(threads.get(0).get("line").asInt()).as("décalée d'une ligne").isEqualTo(4);
    assertThat(threads.get(1).get("line").isNull()).as("ligne réécrite").isTrue();
    assertThat(threads.get(1).get("excerpt").asString()).isEqualTo("b\nC\nD");
    assertThat(threads.get(2).get("line").asInt()).isEqualTo(3);
  }

  @Test
  void fusionsSimultaneesDeuxDemandesUneSeuleFoisChacune() throws Exception {
    var work = clone(anna, repo);
    commit(work, "base", "x", "Départ");
    git(work, "push", "-q", "origin", "main");
    var pulls = new ArrayList<Integer>();
    for (int i = 0; i < 4; i++) {
      git(work, "checkout", "-q", "-B", "b" + i, "main");
      commit(work, "f" + i, "x", "Fichier " + i);
      git(work, "push", "-q", "origin", "b" + i);
      pulls.add(openPull(anna, "b" + i, "Fichier " + i, ""));
    }
    var heads = pulls.stream().map(this::head).toList();
    var next = new java.util.concurrent.atomic.AtomicInteger();
    var statuses = together(8, () -> {
      int i = next.getAndIncrement() % 4;
      return anna.post(api("/pulls/" + pulls.get(i) + "/merge"), Map.of("strategy", "MERGE", "head", heads.get(i), "deleteSource", false)).status();
    });
    assertThat(statuses).filteredOn(s -> s == 200).hasSize(4);
    assertThat(statuses).filteredOn(s -> s == 409).hasSize(4);
    git(work, "fetch", "-q");
    assertThat(git(work, "ls-tree", "--name-only", "origin/main").lines()).containsExactly("base", "f0", "f1", "f2", "f3");
    assertThat(git(work, "rev-list", "--merges", "--count", "origin/main")).isEqualTo("4");
  }

  /** Git a changé, mais le serveur s'est arrêté avant d'en tirer les conséquences. */
  @Test
  void rattrapeUnArretBrutal() throws Exception {
    var work = clone(anna, repo);
    commit(work, "f", "1", "Départ");
    git(work, "push", "-q", "origin", "main");
    int bug = ok(anna.post(api("/tickets"), Map.of("title", "Bogue"))).get("number").asInt();
    git(work, "checkout", "-q", "-b", "suite");
    commit(work, "f", "2", "Suite");
    git(work, "push", "-q", "origin", "suite");
    int pull = openPull(anna, "suite", "Suite", "Corrige #" + bug);
    long id = db.sql("SELECT r.id FROM repository r JOIN account a ON a.id = r.owner_id WHERE a.username = ?").param(anna.name).query(Long.class).single();
    long anna_ = db.sql("SELECT id FROM account WHERE username = ?").param(anna.name).query(Long.class).single();
    // Même état que si la fusion s'était arrêtée juste après avoir déplacé la branche : commit réuni, noté, publié.
    git.with(id, r -> {
      var main = Refs.branch(r, "main").orElseThrow();
      var who = new PersonIdent("Anna", "a@b.test");
      var commit = fr.enclume.git.Writer.commit(r, Refs.branch(r, "suite").orElseThrow().getTree(), List.of(main), who, "Suite");
      db.sql("UPDATE pull SET merge_sha = ?, merged_by = ? WHERE head_sha = ?").params(commit.name(), anna_, Refs.branch(r, "suite").orElseThrow().name()).update();
      return Refs.move(r, "refs/heads/main", main, commit, who, "test");
    });
    assertThat(state(pull)).isEqualTo("OPEN");
    sync.syncAll();
    assertThat(state(pull)).isEqualTo("MERGED");
    assertThat(state(bug)).isEqualTo("CLOSED");
    int entries = ok(anna.get(api("/tickets/" + pull))).get("entries").size();
    sync.syncAll();
    assertThat(ok(anna.get(api("/tickets/" + pull))).get("entries")).as("une seule fois").hasSize(entries);
    ObjectId kept = git.with(id, r -> r.exactRef("refs/pull/" + pull + "/head").getObjectId());
    assertThat(kept.name()).isEqualTo(head(pull));
  }

  @Test
  void numeroteSansDoublonEtFiltre() throws Exception {
    together(20, () -> ok(anna.post(api("/tickets"), Map.of("title", "Ticket simultané", "body", "texte"))));
    ok(anna.post(api("/tickets"), Map.of("title", "Les étiquettes disparaissent", "body", "Depuis hier")));
    ok(anna.post(api("/labels"), Map.of("name", "bogue", "tone", 1)));
    long label = ok(anna.get(api("/labels"))).get(0).get("id").asLong();
    ok(anna.put(api("/tickets/3/labels"), List.of(label)));
    ok(anna.put(api("/tickets/4/state"), Map.of("open", false)));
    var page = ok(anna.get(api("/tickets")));
    assertThat(List.of(page.get("open").asInt(), page.get("closed").asInt())).containsExactly(20, 1);
    assertThat(ok(anna.get(api("/tickets?q=étiquette"))).get("items")).hasSize(1);
    assertThat(ok(anna.get(api("/tickets?label=" + label))).at("/items/0/number").asInt()).isEqualTo(3);
    assertThat(db.sql("SELECT count(DISTINCT number) FROM ticket t JOIN repository r ON r.id = t.repo_id JOIN account a ON a.id = r.owner_id WHERE a.username = ?").param(anna.name).query(Integer.class).single()).isEqualTo(21);
    // Un commentaire ne peut être modifié que par son auteur ; un ancien membre n'est plus prévenu.
    join(ben, "READ");
    ok(ben.post(api("/tickets/1/comments"), Map.of("body", "Je confirme")));
    long comment = ok(anna.get(api("/tickets/1"))).at("/entries/0/id").asLong();
    assertThat(send(anna, "PATCH", api("/tickets/1/comments/" + comment), Map.of("body", "faux")).status()).isEqualTo(403);
    long benId = ok(anna.get(api("/members"))).get(1).get("id").asLong();
    ok(send(anna, "DELETE", api("/members/" + benId), null));
    ok(anna.post(api("/tickets/1/comments"), Map.of("body", "Secret @" + ben.name)));
    assertThat(ok(ben.get("/api/notifications"))).isEmpty();
  }

  // Intégration continue

  private class FakeRunner {
    final String token = ok(anna.post(api("/runners"), Map.of("name", "essai"))).get("token").asString();

    Answer call(JsonNode job, String action, Object body) {
      var headers = job == null ? new String[] {"Authorization", "Bearer " + token} : new String[] {"Authorization", "Bearer " + token, "X-Claim", job.get("claim").asString()};
      return send(null, "POST", "/api/runner/" + (job == null ? "" : "jobs/" + job.get("id").asLong() + "/") + action, body, headers);
    }

    JsonNode claim() {
      return ok(call(null, "claim", null));
    }

    void finish(JsonNode job, boolean success) {
      ok(call(job, "finish", Map.of("success", success, "detail", "")));
    }
  }

  private JsonNode pipeline() {
    var list = ok(anna.get(api("/pipelines")));
    return ok(anna.get(api("/pipelines/" + list.get(0).get("id").asLong())));
  }

  private static List<String> jobs(JsonNode pipeline) {
    return pipeline.get("jobs").valueStream().map(j -> j.get("name").asString() + " " + j.get("status").asString()).toList();
  }

  private void pushPipeline(String file) {
    var blob = anna.get(api("/file?ref=main&path=.enclume.yml")).body().at("/file/blob");
    var body = new java.util.HashMap<String, Object>(Map.of("branch", "main", "path", ".enclume.yml", "text", file, "message", "Pipeline"));
    if (blob.isString()) body.put("blob", blob.asString());
    ok(anna.post(api("/files"), body));
  }

  @Test
  void enchaineLesTravauxEtTientLeJournal() {
    var runner = new FakeRunner();
    pushPipeline("image: alpine\njobs: {un: {script: 'true'}, deux: {script: 'true', needs: un}, trois: {script: 'true', needs: deux}, seul: {script: 'true'}}");
    var one = runner.claim();
    assertThat(one.get("name").asString()).isEqualTo("un");
    assertThat(jobs(pipeline())).containsExactly("un RUNNING", "deux WAITING", "trois WAITING", "seul READY");
    // Le journal ignore un envoi répété et refuse un trou.
    assertThat(ok(runner.call(one, "log", Map.of("position", 0, "text", "bonjour 🔨\n"))).get("size").asInt()).isEqualTo(11);
    ok(runner.call(one, "log", Map.of("position", 0, "text", "bonjour 🔨\n")));
    ok(runner.call(one, "log", Map.of("position", 50, "text", "trou")));
    ok(runner.call(one, "log", Map.of("position", 11, "text", "fin\0\n")));
    assertThat(ok(anna.get(api("/jobs/" + one.get("id").asLong() + "/log"))).get("text").asString()).isEqualTo("bonjour 🔨\nfin\uFFFD\n");
    assertThat(ok(anna.get(api("/jobs/" + one.get("id").asLong() + "/log?from=13"))).get("text").asString()).isEqualTo("n\uFFFD\n");
    var tar = send(null, "GET", "/api/runner/jobs/" + one.get("id").asLong() + "/source", null, "Authorization", "Bearer " + runner.token, "X-Claim", one.get("claim").asString());
    assertThat(tar.raw().body()).contains(".enclume.yml");
    runner.finish(one, true);
    assertThat(runner.call(one, "finish", Map.of("success", true)).status()).as("déjà rendu").isEqualTo(410);
    var two = runner.claim();
    runner.finish(two, false);
    runner.finish(runner.claim(), true);
    assertThat(jobs(pipeline())).containsExactly("un SUCCESS", "deux FAILED", "trois SKIPPED", "seul SUCCESS");
    assertThat(pipeline().at("/pipeline/status").asString()).isEqualTo("FAILED");

    ok(anna.post(api("/pipelines/" + pipeline().at("/pipeline/id").asLong() + "/retry"), null));
    assertThat(jobs(pipeline())).containsExactly("un SUCCESS", "deux READY", "trois WAITING", "seul SUCCESS");
    runner.finish(runner.claim(), true);
    var three = runner.claim();
    ok(anna.post(api("/pipelines/" + pipeline().at("/pipeline/id").asLong() + "/cancel"), null));
    assertThat(runner.call(three, "log", Map.of("position", 0, "text", "x")).status()).isEqualTo(410);
    assertThat(pipeline().at("/pipeline/status").asString()).isEqualTo("CANCELED");
  }

  @Test
  void neConfieUnTravailQuAUnSeulExecuteurEtReprendLesDisparus() throws Exception {
    var runner = new FakeRunner();
    var waiting = Executors.newVirtualThreadPerTaskExecutor();
    var early = waiting.submit(runner::claim);
    Thread.sleep(300);
    pushPipeline("image: alpine\njobs: {a: {script: x}, b: {script: x}, c: {script: x}, d: {script: x}, e: {script: x}}");
    var ids = new ArrayList<Long>(List.of(early.get().get("id").asLong()));
    ids.addAll(together(4, () -> runner.claim().get("id").asLong()));
    assertThat(ids).doesNotHaveDuplicates().hasSize(5);
    // Plus personne ne donne de nouvelles : tout est repris après le délai, et l'ancien titulaire est écarté.
    eventually(() -> jobs(pipeline()).stream().allMatch(j -> j.endsWith("READY")));
    var again = runner.claim();
    assertThat(again.get("id").asLong()).isEqualTo(ids.stream().min(Long::compare).orElseThrow());
    assertThat(runner.call(early.get(), "finish", Map.of("success", true)).status()).isEqualTo(410);
    runner.finish(again, true);
    // Au second abandon, le travail échoue au lieu de tourner sans fin.
    var stuck = runner.claim();
    eventually(() -> jobs(pipeline()).contains(stuck.get("name").asString() + " FAILED"));
    // Un travail rendu proprement n'use pas d'essai.
    var given = runner.claim();
    ok(runner.call(given, "release", null));
    assertThat(jobs(pipeline())).contains(given.get("name").asString() + " READY");
    waiting.shutdown();
  }

  @Test
  void isoleLesExecuteursEtExpliqueUnFichierFaux() {
    var runner = new FakeRunner();
    pushPipeline(CI);
    var job = runner.claim();
    var other = repo;
    ok(ben.post("/api/repos", Map.of("name", "autre", "isPrivate", true)));
    repo = ben.name + "/autre";
    var stranger = ok(ben.post(api("/runners"), Map.of("name", "ben"))).get("token").asString();
    assertThat(send(null, "POST", "/api/runner/jobs/" + job.get("id").asLong() + "/finish", Map.of("success", true), "Authorization", "Bearer " + stranger, "X-Claim", job.get("claim").asString()).status()).isEqualTo(410);
    assertThat(ben.get(api("/jobs/" + job.get("id").asLong() + "/log")).status()).as("par un autre dépôt").isEqualTo(404);
    assertThat(send(null, "POST", "/api/runner/claim", null, "Authorization", "Bearer faux").status()).isEqualTo(401);
    repo = other;
    pushPipeline("jobs: {a: {script: x}}");
    assertThat(pipeline().at("/pipeline/error").asString()).isEqualTo(".enclume.yml : Le travail « a » n'a pas d'image.");
    assertThat(anna.post(api("/pipelines/" + pipeline().at("/pipeline/id").asLong() + "/retry"), null).message()).contains("Corrigez");
  }

  // Temps réel et suppression

  @Test
  void previentLesPagesOuvertesPuisCoupeUnAccesRetire() throws Exception {
    join(ben, "READ");
    var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + api("/events"))).header("Cookie", ben.cookie).build();
    var lines = new java.util.concurrent.LinkedBlockingQueue<String>();
    var stream = http.sendAsync(request, BodyHandlers.fromLineSubscriber(new java.util.concurrent.Flow.Subscriber<>() {
      @Override
      public void onSubscribe(java.util.concurrent.Flow.Subscription s) {
        s.request(Long.MAX_VALUE);
      }

      @Override
      public void onNext(String line) {
        lines.add(line);
      }

      @Override
      public void onError(Throwable e) {}

      @Override
      public void onComplete() {}
    }));
    assertThat(lines.poll(5, java.util.concurrent.TimeUnit.SECONDS)).startsWith(":");
    ok(anna.post(api("/tickets"), Map.of("title", "Nouveau")));
    eventually(() -> lines.contains("data: tickets"));
    long benId = ok(anna.get(api("/members"))).get(1).get("id").asLong();
    ok(send(anna, "DELETE", api("/members/" + benId), null));
    stream.get(25, java.util.concurrent.TimeUnit.SECONDS);
  }

  @Test
  void supprimeUnDepotEtSesFichiers() {
    pushPipeline(CI);
    ok(anna.post(api("/tickets"), Map.of("title", "x")));
    join(ben, "ADMIN");
    assertThat(send(ben, "DELETE", api(""), null).status()).isEqualTo(403);
    long id = db.sql("SELECT r.id FROM repository r JOIN account a ON a.id = r.owner_id WHERE a.username = ?").param(anna.name).query(Long.class).single();
    assertThat(Path.of("target/donnees-test/repos/" + id + ".git")).exists();
    ok(send(anna, "DELETE", api(""), null));
    assertThat(anna.get(api("")).status()).isEqualTo(404);
    assertThat(Path.of("target/donnees-test/repos/" + id + ".git")).doesNotExist();
  }
}
