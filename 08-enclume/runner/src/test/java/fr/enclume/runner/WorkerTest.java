package fr.enclume.runner;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

/** Vrais processus face à un faux serveur qui perd des réponses. */
@Timeout(60)
class WorkerTest {
  private static final JsonMapper JSON = JsonMapper.builder().build();
  @TempDir Path folder;
  private final BlockingQueue<Job> jobs = new LinkedBlockingQueue<>();
  private final BlockingQueue<String> results = new LinkedBlockingQueue<>();
  private final StringBuffer log = new StringBuffer();
  private final AtomicInteger calls = new AtomicInteger();
  private volatile boolean canceled;
  private HttpServer http;
  private Worker worker;

  @BeforeEach
  void start() throws Exception {
    Files.writeString(folder.resolve("été.txt"), "contenu\n");
    Processes.run(new ProcessBuilder("tar", "-cf", folder.resolve("source.tar").toString(), "-C", folder.toString(), "été.txt"));
    http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    http.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    http.createContext("/api/runner/", this::answer);
    http.start();
    worker = new Worker(new Server(URI.create("http://127.0.0.1:" + http.getAddress().getPort() + "/"), "jeton"), new ShellSandbox(), 1);
    Thread.startVirtualThread(() -> {
      try {
        worker.run();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    });
  }

  @AfterEach
  void stop() {
    worker.stop(Duration.ofSeconds(5));
    http.stop(0);
  }

  private void answer(HttpExchange x) throws IOException {
    var path = x.getRequestURI().getPath();
    var body = new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    byte[] answer = {};
    int status = 200;
    if (path.endsWith("/claim")) {
      Job job = null;
      try {
        job = jobs.poll(200, TimeUnit.MILLISECONDS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      if (job == null) status = 204;
      else answer = JSON.writeValueAsBytes(job);
    } else if (canceled) status = 410;
    else if (path.endsWith("/source")) answer = Files.readAllBytes(folder.resolve("source.tar"));
    else if (path.endsWith("/log")) {
      var sent = JSON.readTree(body);
      if (sent.get("position").asInt() == log.length()) log.append(sent.get("text").asString());
      // Une fois sur deux, le morceau est enregistré mais la réponse se perd.
      if (calls.incrementAndGet() % 2 == 1) status = 500;
      answer = ("{\"size\":" + log.length() + "}").getBytes();
    } else results.add(path.substring(path.lastIndexOf('/') + 1) + " " + body);
    x.sendResponseHeaders(status, status == 204 ? -1 : answer.length);
    if (status != 204) x.getResponseBody().write(answer);
    x.close();
  }

  private static Job job(String script) {
    return new Job(1, "preuve", "anna/projet", "test", "refs/heads/main", "abc", "alpine", script, 1);
  }

  private String result() throws InterruptedException {
    return results.poll(30, TimeUnit.SECONDS);
  }

  @Test
  void executeEtEnvoieLeJournalSansPerteNiDoublon() throws Exception {
    jobs.add(job("cat été.txt\necho $ENCLUME_REPO\nfor i in 1 2 3 4 5 6; do echo ligne $i 🔨; sleep 0.3; done\nenv"));
    assertThat(result()).contains("\"success\":true");
    var lines = log.toString().lines().filter(l -> !l.startsWith("+")).toList();
    assertThat(lines).startsWith("contenu", "anna/projet", "ligne 1 🔨", "ligne 2 🔨", "ligne 3 🔨", "ligne 4 🔨", "ligne 5 🔨", "ligne 6 🔨");
    assertThat(log).doesNotContain("RUNNER_TOKEN", "TEST_DATABASE_URL");
  }

  @Test
  void sArreteALaPremiereErreur() throws Exception {
    jobs.add(job("echo avant\nfalse\necho apres"));
    assertThat(result()).contains("\"success\":false", "Code de sortie 1.");
    assertThat(log).contains("avant").doesNotContain("apres");
  }

  @Test
  void uneAnnulationTueLeTravailEtSesEnfants() throws Exception {
    var witness = folder.resolve("temoin");
    jobs.add(job("(while true; do date +%N > " + witness + "; sleep 0.1; done) &\nwhile true; do echo encore; sleep 0.1; done"));
    while (!Files.exists(witness)) Thread.sleep(50);
    canceled = true;
    Thread.sleep(2_500);
    var last = Files.readString(witness);
    Thread.sleep(500);
    assertThat(Files.readString(witness)).as("plus rien ne tourne").isEqualTo(last);
    assertThat(results).isEmpty();
    canceled = false;
    jobs.add(job("true"));
    assertThat(result()).contains("\"success\":true");
  }

  @Test
  void rendSonTravailEnSArretant() throws Exception {
    jobs.add(job("echo parti; sleep 60"));
    while (!log.toString().contains("parti\n")) Thread.sleep(50);
    worker.stop(Duration.ofSeconds(5));
    assertThat(result()).startsWith("release");
  }

  @Test
  void leConteneurEstLimiteEtNInterpretePasLImageCommeUneOption() {
    var command = new DockerSandbox("1g", "1", "none").create(job("true"), "nom");
    assertThat(command).containsSubsequence(List.of("--cap-drop", "ALL")).containsSubsequence(List.of("--memory", "1g")).containsSubsequence(List.of("--network", "none"));
    assertThat(command).endsWith("--", "alpine", "-c", "set -ex\ntrue");
  }
}
