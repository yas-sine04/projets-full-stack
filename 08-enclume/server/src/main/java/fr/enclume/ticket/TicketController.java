package fr.enclume.ticket;

import fr.enclume.ApiException;
import fr.enclume.account.Viewer;
import fr.enclume.repo.Repo;
import fr.enclume.repo.Repositories;
import fr.enclume.repo.Role;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
class TicketController {
  private static final String REPO = "/api/repos/{owner}/{name}";
  private static final String TICKET = REPO + "/tickets/{number}";
  private static final String PULL = REPO + "/pulls/{number}";

  record Text(String title, String body) {}

  record State(boolean open) {}

  record NewLabel(String name, int tone) {}

  record NewPull(String source, String target, String title, String body) {}

  record Review(boolean approve, String body, String sha) {}

  record NewThread(String path, boolean oldSide, int line, String sha, String body) {}

  record Resolved(boolean resolved) {}

  record MergeRequest(PullSync.Strategy strategy, String head, boolean deleteSource) {}

  private final Repositories repositories;
  private final Tickets tickets;
  private final Pulls pulls;
  private final PullSync sync;

  TicketController(Repositories repositories, Tickets tickets, Pulls pulls, PullSync sync) {
    this.repositories = repositories;
    this.tickets = tickets;
    this.pulls = pulls;
    this.sync = sync;
  }

  private Repo read(Viewer viewer, String owner, String name) {
    return repositories.get(viewer, owner, name, Role.READ);
  }

  private Repo write(Viewer viewer, String owner, String name) {
    return repositories.get(viewer, owner, name, Role.WRITE);
  }

  // Tickets

  @GetMapping(REPO + "/tickets")
  Tickets.Page list(Viewer viewer, @PathVariable String owner, @PathVariable String name, @RequestParam(defaultValue = "false") boolean pulls, @RequestParam(defaultValue = "true") boolean open,
      @RequestParam(required = false) Long label, @RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "1") int page) {
    if (page < 1 || page > 1_000) throw ApiException.invalid("Page invalide.");
    return tickets.list(read(viewer, owner, name), pulls, open, label, q, page);
  }

  @PostMapping(REPO + "/tickets")
  Map<String, Integer> create(Viewer viewer, @PathVariable String owner, @PathVariable String name, @RequestBody Text body) {
    return Map.of("number", tickets.create(read(viewer, owner, name), viewer, body.title(), body.body()));
  }

  @GetMapping(TICKET)
  Tickets.View view(Viewer viewer, @PathVariable String owner, @PathVariable String name, @PathVariable int number) {
    return tickets.view(viewer, read(viewer, owner, name), number);
  }

  @PatchMapping(TICKET)
  void edit(Viewer viewer, @PathVariable String owner, @PathVariable String name, @PathVariable int number, @RequestBody Text body) {
    tickets.edit(read(viewer, owner, name), viewer, number, body.title(), body.body());
  }

  @PostMapping(TICKET + "/comments")
  void comment(Viewer viewer, @PathVariable String owner, @PathVariable String name, @PathVariable int number, @RequestBody Text body) {
    tickets.comment(read(viewer, owner, name), viewer, number, body.body());
  }

  @PatchMapping(TICKET + "/comments/{id}")
  void editComment(Viewer viewer, @PathVariable String owner, @PathVariable String name, @PathVariable int number, @PathVariable long id, @RequestBody Text body) {
    tickets.editComment(read(viewer, owner, name), viewer, number, id, body.body());
  }

  @PutMapping(TICKET + "/state")
  void state(Viewer viewer, @PathVariable String owner, @PathVariable String name, @PathVariable int number, @RequestBody State body) {
    var repo = read(viewer, owner, name);
    tickets.setOpen(repo, viewer, number, body.open());
    if (body.open() && tickets.ref(repo, number).isPull()) sync.reopened(repo, number, viewer.account());
  }

  @PutMapping(TICKET + "/labels")
  void setLabels(Viewer viewer, @PathVariable String owner, @PathVariable String name, @PathVariable int number, @RequestBody List<Long> ids) {
    tickets.setLabels(write(viewer, owner, name), number, ids);
  }

  @PutMapping(TICKET + "/assignees")
  void setAssignees(Viewer viewer, @PathVariable String owner, @PathVariable String name, @PathVariable int number, @RequestBody List<String> usernames) {
    tickets.setAssignees(write(viewer, owner, name), viewer, number, usernames);
  }

  @GetMapping(REPO + "/labels")
  List<Tickets.Label> labels(Viewer viewer, @PathVariable String owner, @PathVariable String name) {
    return tickets.labels(read(viewer, owner, name));
  }

  @PostMapping(REPO + "/labels")
  void addLabel(Viewer viewer, @PathVariable String owner, @PathVariable String name, @RequestBody NewLabel body) {
    tickets.addLabel(write(viewer, owner, name), body.name(), body.tone());
  }

  @DeleteMapping(REPO + "/labels/{id}")
  void removeLabel(Viewer viewer, @PathVariable String owner, @PathVariable String name, @PathVariable long id) {
    tickets.removeLabel(write(viewer, owner, name), id);
  }

  // Demandes de fusion

  @GetMapping(REPO + "/compare")
  Pulls.Changes compare(Viewer viewer, @PathVariable String owner, @PathVariable String name, @RequestParam String target, @RequestParam String source) {
    return pulls.compare(read(viewer, owner, name), target, source);
  }

  @PostMapping(REPO + "/pulls")
  Map<String, Integer> open(Viewer viewer, @PathVariable String owner, @PathVariable String name, @RequestBody NewPull body) {
    var repo = write(viewer, owner, name);
    sync.sync(repo.id(), viewer.account());
    return Map.of("number", pulls.create(repo, viewer, body.source(), body.target(), body.title(), body.body()));
  }

  @GetMapping(PULL)
  Pulls.View pull(Viewer viewer, @PathVariable String owner, @PathVariable String name, @PathVariable int number) {
    return pulls.view(read(viewer, owner, name), number);
  }

  @GetMapping(PULL + "/changes")
  Pulls.Changes changes(Viewer viewer, @PathVariable String owner, @PathVariable String name, @PathVariable int number) {
    return pulls.changes(read(viewer, owner, name), number);
  }

  @PostMapping(PULL + "/reviews")
  void review(Viewer viewer, @PathVariable String owner, @PathVariable String name, @PathVariable int number, @RequestBody Review body) {
    pulls.review(write(viewer, owner, name), viewer, number, body.approve(), body.body(), body.sha());
  }

  @GetMapping(PULL + "/threads")
  List<Pulls.Thread> threads(Viewer viewer, @PathVariable String owner, @PathVariable String name, @PathVariable int number) {
    return pulls.threads(read(viewer, owner, name), number);
  }

  @PostMapping(PULL + "/threads")
  void openThread(Viewer viewer, @PathVariable String owner, @PathVariable String name, @PathVariable int number, @RequestBody NewThread body) {
    pulls.openThread(read(viewer, owner, name), viewer, number, body.path(), body.oldSide(), body.line(), body.sha(), body.body());
  }

  @PostMapping(PULL + "/threads/{thread}/replies")
  void reply(Viewer viewer, @PathVariable String owner, @PathVariable String name, @PathVariable int number, @PathVariable long thread, @RequestBody Text body) {
    pulls.reply(read(viewer, owner, name), viewer, number, thread, body.body());
  }

  @PutMapping(PULL + "/threads/{thread}")
  void resolve(Viewer viewer, @PathVariable String owner, @PathVariable String name, @PathVariable int number, @PathVariable long thread, @RequestBody Resolved body) {
    pulls.resolve(read(viewer, owner, name), viewer, number, thread, body.resolved());
  }

  @PostMapping(PULL + "/merge")
  void merge(Viewer viewer, @PathVariable String owner, @PathVariable String name, @PathVariable int number, @RequestBody MergeRequest body) {
    sync.merge(write(viewer, owner, name), viewer.account(), number, body.strategy() == null ? PullSync.Strategy.MERGE : body.strategy(), body.head(), body.deleteSource());
  }

  // Notifications

  @GetMapping("/api/notifications")
  List<Tickets.Notice> notifications(Viewer viewer) {
    return tickets.notifications(viewer.require());
  }

  @PostMapping("/api/notifications/read")
  void readAll(Viewer viewer) {
    tickets.readAll(viewer.require());
  }
}
