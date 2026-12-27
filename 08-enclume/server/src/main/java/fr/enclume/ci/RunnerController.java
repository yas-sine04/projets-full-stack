package fr.enclume.ci;

import fr.enclume.ApiException;
import fr.enclume.git.Archives;
import fr.enclume.git.GitStore;
import fr.enclume.git.Refs;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Ce que les exécuteurs appellent. */
@RestController
@RequestMapping("/api/runner")
class RunnerController {
  record Output(int position, String text) {}

  record Result(boolean success, String detail) {}

  private final Jobs jobs;
  private final GitStore git;

  RunnerController(Jobs jobs, GitStore git) {
    this.jobs = jobs;
    this.git = git;
  }

  private Jobs.Runner runner(String header) {
    return jobs.authenticate(header.startsWith("Bearer ") ? header.substring(7) : "");
  }

  @PostMapping("/claim")
  ResponseEntity<Jobs.Claimed> claim(@RequestHeader("Authorization") String token) {
    return jobs.claim(runner(token)).map(ResponseEntity::ok).orElse(ResponseEntity.noContent().build());
  }

  @GetMapping("/jobs/{id}/source")
  void source(@RequestHeader("Authorization") String token, @RequestHeader("X-Claim") String claim, @PathVariable long id, HttpServletResponse response) throws IOException {
    var source = jobs.source(runner(token), id, claim);
    try (var repository = git.open(source.repoId())) {
      var commit = Refs.resolve(repository, source.sha()).orElseThrow(() -> ApiException.notFound("Ce commit n'existe plus."));
      response.setContentType("application/x-tar");
      Archives.tar(repository, commit, response.getOutputStream());
    }
  }

  @PostMapping("/jobs/{id}/log")
  Map<String, Integer> log(@RequestHeader("Authorization") String token, @RequestHeader("X-Claim") String claim, @PathVariable long id, @RequestBody Output body) {
    return Map.of("size", jobs.append(runner(token), id, claim, body.position(), body.text()));
  }

  @PostMapping("/jobs/{id}/finish")
  void finish(@RequestHeader("Authorization") String token, @RequestHeader("X-Claim") String claim, @PathVariable long id, @RequestBody Result body) {
    jobs.finish(runner(token), id, claim, body.success(), body.detail());
  }

  @PostMapping("/jobs/{id}/release")
  void release(@RequestHeader("Authorization") String token, @RequestHeader("X-Claim") String claim, @PathVariable long id) {
    jobs.release(runner(token), id, claim);
  }
}
