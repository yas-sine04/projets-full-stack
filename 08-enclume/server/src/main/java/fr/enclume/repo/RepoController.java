package fr.enclume.repo;

import fr.enclume.ApiException;
import fr.enclume.account.Viewer;
import fr.enclume.live.Live;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/repos")
class RepoController {
  record NewRepo(String name, String description, boolean isPrivate) {}

  record Changes(String description, Boolean isPrivate, String defaultBranch) {}

  record NewMember(String username, Role role) {}

  private final Repositories repositories;
  private final Live live;

  RepoController(Repositories repositories, Live live) {
    this.repositories = repositories;
    this.live = live;
  }

  @GetMapping
  List<Repositories.Summary> list(Viewer viewer, @RequestParam(defaultValue = "") String q) {
    return repositories.list(viewer, q);
  }

  @PostMapping
  Repo create(Viewer viewer, @RequestBody NewRepo body) {
    if (body.name() == null) throw ApiException.invalid("Nommez le dépôt.");
    return repositories.create(viewer.require(), body.name(), body.description(), body.isPrivate());
  }

  @GetMapping("/{owner}/{name}")
  Repo get(Viewer viewer, @PathVariable String owner, @PathVariable String name) {
    return repositories.get(viewer, owner, name, Role.READ);
  }

  @PatchMapping("/{owner}/{name}")
  void update(Viewer viewer, @PathVariable String owner, @PathVariable String name, @RequestBody Changes body) {
    repositories.update(repositories.get(viewer, owner, name, Role.ADMIN), body.description(), body.isPrivate(), body.defaultBranch());
  }

  @DeleteMapping("/{owner}/{name}")
  void delete(Viewer viewer, @PathVariable String owner, @PathVariable String name) {
    var repo = repositories.get(viewer, owner, name, Role.ADMIN);
    if (repo.ownerId() != viewer.id()) throw ApiException.forbidden("Seul le propriétaire peut supprimer le dépôt.");
    repositories.delete(repo);
  }

  @GetMapping("/{owner}/{name}/members")
  List<Repositories.Member> members(Viewer viewer, @PathVariable String owner, @PathVariable String name) {
    return repositories.members(repositories.get(viewer, owner, name, Role.READ));
  }

  @PutMapping("/{owner}/{name}/members")
  void setMember(Viewer viewer, @PathVariable String owner, @PathVariable String name, @RequestBody NewMember body) {
    if (body.username() == null || body.role() == null) throw ApiException.invalid("Indiquez un identifiant et un rôle.");
    repositories.setMember(repositories.get(viewer, owner, name, Role.ADMIN), body.username(), body.role());
  }

  @DeleteMapping("/{owner}/{name}/members/{id}")
  void removeMember(Viewer viewer, @PathVariable String owner, @PathVariable String name, @PathVariable long id) {
    // On peut toujours quitter un dépôt soi-même.
    repositories.removeMember(repositories.get(viewer, owner, name, id == viewer.id() ? Role.READ : Role.ADMIN), id);
  }

  @GetMapping("/{owner}/{name}/protections")
  List<Repositories.Protection> protections(Viewer viewer, @PathVariable String owner, @PathVariable String name) {
    return repositories.protections(repositories.get(viewer, owner, name, Role.READ).id());
  }

  @PutMapping("/{owner}/{name}/protections")
  void protect(Viewer viewer, @PathVariable String owner, @PathVariable String name, @RequestBody Repositories.Protection body) {
    repositories.protect(repositories.get(viewer, owner, name, Role.ADMIN), body.branch(), body.approvals(), body.requireCi());
  }

  @DeleteMapping("/{owner}/{name}/protections")
  void unprotect(Viewer viewer, @PathVariable String owner, @PathVariable String name, @RequestParam String branch) {
    repositories.unprotect(repositories.get(viewer, owner, name, Role.ADMIN), branch);
  }

  @GetMapping(path = "/{owner}/{name}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  SseEmitter events(Viewer viewer, @PathVariable String owner, @PathVariable String name) {
    var repo = repositories.get(viewer, owner, name, Role.READ);
    return live.subscribe(repo.id(), () -> repositories.find(viewer, owner, name).isPresent());
  }
}
