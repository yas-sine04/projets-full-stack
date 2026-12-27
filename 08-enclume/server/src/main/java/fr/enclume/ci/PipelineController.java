package fr.enclume.ci;

import fr.enclume.account.Viewer;
import fr.enclume.repo.Repositories;
import fr.enclume.repo.Role;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/repos/{owner}/{name}")
class PipelineController {
  record NewRunner(String name) {}

  private final Repositories repositories;
  private final Pipelines pipelines;
  private final Jobs jobs;

  PipelineController(Repositories repositories, Pipelines pipelines, Jobs jobs) {
    this.repositories = repositories;
    this.pipelines = pipelines;
    this.jobs = jobs;
  }

  private long repo(Viewer viewer, String owner, String name, Role role) {
    return repositories.get(viewer, owner, name, role).id();
  }

  @GetMapping("/pipelines")
  List<Pipelines.Summary> list(Viewer viewer, @PathVariable String owner, @PathVariable String name, @RequestParam(required = false) Long before) {
    return pipelines.list(repo(viewer, owner, name, Role.READ), before);
  }

  @GetMapping("/pipelines/{id}")
  Pipelines.View view(Viewer viewer, @PathVariable String owner, @PathVariable String name, @PathVariable long id) {
    return pipelines.view(repo(viewer, owner, name, Role.READ), id);
  }

  @PostMapping("/pipelines/{id}/cancel")
  void cancel(Viewer viewer, @PathVariable String owner, @PathVariable String name, @PathVariable long id) {
    pipelines.cancel(repo(viewer, owner, name, Role.WRITE), id);
  }

  @PostMapping("/pipelines/{id}/retry")
  void retry(Viewer viewer, @PathVariable String owner, @PathVariable String name, @PathVariable long id) {
    pipelines.retry(repo(viewer, owner, name, Role.WRITE), id);
  }

  @GetMapping("/jobs/{id}/log")
  Pipelines.Log log(Viewer viewer, @PathVariable String owner, @PathVariable String name, @PathVariable long id, @RequestParam(defaultValue = "0") int from) {
    return pipelines.log(repo(viewer, owner, name, Role.READ), id, from);
  }

  @GetMapping("/runners")
  List<Jobs.RunnerView> runners(Viewer viewer, @PathVariable String owner, @PathVariable String name) {
    return jobs.runners(repo(viewer, owner, name, Role.ADMIN));
  }

  @PostMapping("/runners")
  Map<String, String> addRunner(Viewer viewer, @PathVariable String owner, @PathVariable String name, @RequestBody NewRunner body) {
    return Map.of("token", jobs.addRunner(repo(viewer, owner, name, Role.ADMIN), body.name()));
  }

  @DeleteMapping("/runners/{id}")
  void removeRunner(Viewer viewer, @PathVariable String owner, @PathVariable String name, @PathVariable long id) {
    jobs.removeRunner(repo(viewer, owner, name, Role.ADMIN), id);
  }
}
