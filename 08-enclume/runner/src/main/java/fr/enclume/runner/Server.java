package fr.enclume.runner;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import tools.jackson.databind.json.JsonMapper;

/** Échanges avec le serveur. */
final class Server {
  /** Le travail a été annulé ou confié à un autre : inutile de continuer. */
  static final class LostJob extends IOException {
    LostJob() {
      super("travail perdu");
    }
  }

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(10)).build();
  private final URI base;
  private final String token;

  Server(URI base, String token) {
    this.base = URI.create(base.toString().replaceAll("/+$", "") + "/api/runner/");
    this.token = token;
  }

  private HttpRequest.Builder request(String path, Job job) {
    var request = HttpRequest.newBuilder(base.resolve(path)).timeout(Duration.ofSeconds(40)).header("Authorization", "Bearer " + token).header("Content-Type", "application/json");
    if (job != null) request.header("X-Claim", job.claim());
    return request;
  }

  private <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler) throws IOException, InterruptedException {
    var response = http.send(request, handler);
    if (response.statusCode() == 410) throw new LostJob();
    if (response.statusCode() >= 300) throw new IOException("Le serveur a répondu " + response.statusCode());
    return response;
  }

  Optional<Job> claim() throws IOException, InterruptedException {
    var response = send(request("claim", null).POST(BodyPublishers.noBody()).build(), BodyHandlers.ofString());
    return response.statusCode() == 204 ? Optional.empty() : Optional.of(JSON.readValue(response.body(), Job.class));
  }

  void source(Job job, Path file) throws IOException, InterruptedException {
    send(request("jobs/" + job.id() + "/source", job).timeout(Duration.ofMinutes(5)).GET().build(), BodyHandlers.ofFile(file));
  }

  /** Renvoie la taille du journal connue du serveur. */
  int log(Job job, int position, String text) throws IOException, InterruptedException {
    var body = JSON.writeValueAsString(Map.of("position", position, "text", text));
    return JSON.readTree(send(request("jobs/" + job.id() + "/log", job).POST(BodyPublishers.ofString(body)).build(), BodyHandlers.ofString()).body()).get("size").asInt();
  }

  void finish(Job job, boolean success, String detail) throws IOException, InterruptedException {
    var body = JSON.writeValueAsString(Map.of("success", success, "detail", detail));
    send(request("jobs/" + job.id() + "/finish", job).POST(BodyPublishers.ofString(body)).build(), BodyHandlers.discarding());
  }

  void release(Job job) throws IOException, InterruptedException {
    send(request("jobs/" + job.id() + "/release", job).POST(BodyPublishers.noBody()).build(), BodyHandlers.discarding());
  }
}
