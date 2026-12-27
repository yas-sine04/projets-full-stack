package fr.enclume.code;

import fr.enclume.ApiException;
import fr.enclume.account.Viewer;
import fr.enclume.ci.Pipelines;
import fr.enclume.git.Browser;
import fr.enclume.git.CommitInfo;
import fr.enclume.git.Diffs;
import fr.enclume.git.GitStore;
import fr.enclume.git.Refs;
import fr.enclume.git.Writer;
import fr.enclume.repo.Repo;
import fr.enclume.repo.Repositories;
import fr.enclume.repo.Role;
import fr.enclume.text.Markdown;
import fr.enclume.ticket.PullSync;
import fr.enclume.ticket.Pulls;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Consultation du code, et petites modifications faites depuis le navigateur. */
@RestController
@RequestMapping("/api/repos/{owner}/{name}")
class CodeController {
  record Branch(String name, CommitInfo commit, boolean isProtected) {}

  record Branches(List<Branch> branches, List<String> tags) {}

  record Folder(String sha, CommitInfo last, String ci, List<Browser.Entry> entries, String readmeName, String readmeHtml) {}

  record FileView(String sha, Browser.File file, CommitInfo last, String html) {}

  record CommitView(CommitInfo commit, String ci, Diffs.Diff diff) {}

  /** blob : version sur laquelle repose la modification, null pour un nouveau fichier. text null : suppression. */
  record Change(String branch, String newBranch, String path, String blob, String text, String message) {}

  private final Repositories repositories;
  private final GitStore git;
  private final Pipelines pipelines;
  private final PullSync sync;

  CodeController(Repositories repositories, GitStore git, Pipelines pipelines, PullSync sync) {
    this.repositories = repositories;
    this.git = git;
    this.pipelines = pipelines;
    this.sync = sync;
  }

  private Repo read(Viewer viewer, String owner, String name) {
    return repositories.get(viewer, owner, name, Role.READ);
  }

  private static RevCommit commit(Repository r, String ref) throws IOException {
    return Refs.resolve(r, ref).orElseThrow(() -> ApiException.notFound("« " + ref + " » n'est ni une branche, ni une étiquette, ni un commit de ce dépôt."));
  }

  private static ApiException missing(String path) {
    return ApiException.notFound("« " + path + " » n'existe pas ici.");
  }

  @GetMapping("/branches")
  Branches branches(Viewer viewer, @PathVariable String owner, @PathVariable String name) {
    var repo = read(viewer, owner, name);
    var guarded = repositories.protections(repo.id()).stream().map(Repositories.Protection::branch).toList();
    return git.with(repo.id(), r -> {
      var branches = new ArrayList<Branch>();
      var tags = new ArrayList<String>();
      for (var ref : Refs.all(r).keySet()) {
        if (ref.startsWith(Constants.R_TAGS)) tags.add(ref.substring(Constants.R_TAGS.length()));
        else {
          var branch = ref.substring(Constants.R_HEADS.length());
          var head = Refs.branch(r, branch);
          if (head.isPresent()) branches.add(new Branch(branch, Browser.info(head.get()), guarded.contains(branch)));
        }
      }
      return new Branches(branches, tags.reversed());
    });
  }

  @DeleteMapping("/branches")
  void deleteBranch(Viewer viewer, @PathVariable String owner, @PathVariable String name, @RequestParam String branch) {
    var repo = repositories.get(viewer, owner, name, Role.WRITE);
    if (branch.equals(repo.defaultBranch())) throw ApiException.conflict("La branche par défaut ne peut pas être supprimée.");
    if (repositories.protection(repo.id(), branch).isPresent()) throw ApiException.forbidden("Cette branche est protégée.");
    git.with(repo.id(), r -> {
      if (Refs.branch(r, branch).isEmpty()) throw missing(branch);
      Refs.delete(r, Constants.R_HEADS + branch);
      return null;
    });
    sync.sync(repo.id(), viewer.account());
  }

  @GetMapping("/tree")
  Folder tree(Viewer viewer, @PathVariable String owner, @PathVariable String name, @RequestParam String ref, @RequestParam(defaultValue = "") String path) {
    var repo = read(viewer, owner, name);
    return git.with(repo.id(), r -> {
      var commit = commit(r, ref);
      var entries = Browser.directory(r, commit, path).orElseThrow(() -> missing(path));
      var last = Browser.history(r, commit, path, 0, 1);
      String readme = null;
      String html = null;
      for (var entry : entries) {
        if (entry.type() != Browser.Type.FILE || !entry.name().toLowerCase(Locale.ROOT).matches("(readme|lisezmoi)\\.md")) continue;
        var file = Browser.file(r, commit, entry.path()).orElseThrow();
        if (file.text() == null) continue;
        readme = entry.name();
        html = Markdown.html(file.text(), new Markdown.Context(repo.fullName(), ref, path));
        break;
      }
      return new Folder(commit.name(), last.isEmpty() ? null : last.getFirst(), pipelines.status(repo.id(), commit.name()).orElse(null), entries, readme, html);
    });
  }

  @GetMapping("/file")
  FileView file(Viewer viewer, @PathVariable String owner, @PathVariable String name, @RequestParam String ref, @RequestParam String path) {
    var repo = read(viewer, owner, name);
    return git.with(repo.id(), r -> {
      var commit = commit(r, ref);
      var file = Browser.file(r, commit, path).orElseThrow(() -> missing(path));
      var last = Browser.history(r, commit, path, 0, 1);
      int cut = path.lastIndexOf('/');
      var html = file.text() != null && path.toLowerCase(Locale.ROOT).endsWith(".md") ? Markdown.html(file.text(), new Markdown.Context(repo.fullName(), ref, cut < 0 ? "" : path.substring(0, cut))) : null;
      return new FileView(commit.name(), file, last.isEmpty() ? null : last.getFirst(), html);
    });
  }

  /** Contenu brut. Jamais servi comme une page : un fichier HTML ou SVG du dépôt ne doit pas agir au nom du site. */
  @GetMapping("/raw")
  void raw(Viewer viewer, @PathVariable String owner, @PathVariable String name, @RequestParam String ref, @RequestParam String path, HttpServletResponse response) throws IOException {
    var repo = read(viewer, owner, name);
    try (var r = git.open(repo.id())) {
      var loader = Browser.raw(r, commit(r, ref), path).orElseThrow(() -> missing(path));
      var extension = path.substring(path.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
      var image = Map.of("png", "image/png", "jpg", "image/jpeg", "jpeg", "image/jpeg", "gif", "image/gif", "webp", "image/webp").get(extension);
      response.setContentType(image != null ? image : loader.isLarge() || org.eclipse.jgit.diff.RawText.isBinary(loader.getCachedBytes()) ? "application/octet-stream" : "text/plain;charset=UTF-8");
      response.setHeader("Content-Security-Policy", "default-src 'none'; sandbox");
      response.setContentLengthLong(loader.getSize());
      loader.copyTo(response.getOutputStream());
    }
  }

  @GetMapping("/commits")
  List<CommitInfo> commits(Viewer viewer, @PathVariable String owner, @PathVariable String name, @RequestParam String ref, @RequestParam(defaultValue = "") String path, @RequestParam(defaultValue = "0") int skip) {
    if (skip < 0 || skip > 100_000) throw ApiException.invalid("Page invalide.");
    return git.with(read(viewer, owner, name).id(), r -> Browser.history(r, commit(r, ref), path, skip, 30));
  }

  @GetMapping("/commits/{sha}")
  CommitView commit(Viewer viewer, @PathVariable String owner, @PathVariable String name, @PathVariable String sha) {
    var repo = read(viewer, owner, name);
    return git.with(repo.id(), r -> {
      var commit = commit(r, sha);
      var parent = commit.getParentCount() == 0 ? null : Refs.commit(r, commit.getParent(0)).orElse(null);
      return new CommitView(Browser.info(commit), pipelines.status(repo.id(), commit.name()).orElse(null), Diffs.between(r, parent, commit));
    });
  }

  @GetMapping("/blame")
  Browser.Blame blame(Viewer viewer, @PathVariable String owner, @PathVariable String name, @RequestParam String ref, @RequestParam String path) {
    return git.with(read(viewer, owner, name).id(), r -> Browser.blame(r, commit(r, ref), path).orElseThrow(() -> missing(path)));
  }

  @GetMapping("/search")
  Browser.Hits search(Viewer viewer, @PathVariable String owner, @PathVariable String name, @RequestParam String ref, @RequestParam String q) {
    if (q.strip().length() < 2 || q.length() > 200) throw ApiException.invalid("Cherchez un texte de 2 à 200 caractères.");
    return git.with(read(viewer, owner, name).id(), r -> Browser.search(r, commit(r, ref), q.strip(), 3_000));
  }

  /** Écrit un fichier dans un nouveau commit, sur la branche ou sur une nouvelle branche qui en part. */
  @PostMapping("/files")
  Map<String, String> write(Viewer viewer, @PathVariable String owner, @PathVariable String name, @RequestBody Change body) {
    var repo = repositories.get(viewer, owner, name, Role.WRITE);
    var target = body.newBranch() == null || body.newBranch().isBlank() ? body.branch() : body.newBranch().strip();
    if (!Refs.validBranch(target)) throw ApiException.invalid("Nom de branche invalide.");
    if (body.path() == null || !Writer.validPath(body.path())) throw ApiException.invalid("Chemin de fichier invalide.");
    if (body.text() != null && body.text().length() > Browser.MAX_TEXT) throw ApiException.invalid("Le fichier est trop gros pour être modifié ici.");
    if (body.message() == null || body.message().isBlank() || body.message().length() > 5_000) throw ApiException.invalid("Décrivez la modification.");
    git.with(repo.id(), r -> {
      var parent = Refs.branch(r, body.branch()).orElse(null);
      if (parent == null && !Refs.all(r).isEmpty()) throw missing(body.branch());
      boolean fresh = !target.equals(body.branch());
      if (fresh && Refs.branch(r, target).isPresent()) throw ApiException.conflict("La branche « " + target + " » existe déjà.");
      if (repositories.protection(repo.id(), target).isPresent() && parent != null) throw ApiException.forbidden("« " + target + " » est protégée : enregistrez sur une nouvelle branche, puis ouvrez une demande de fusion.");
      var current = parent == null ? null : Browser.file(r, parent, body.path()).map(Browser.File::blob).orElse(null);
      if (!java.util.Objects.equals(current, body.blob())) throw ApiException.conflict(body.blob() == null ? "Un fichier existe déjà à cet endroit." : "Ce fichier a changé depuis que vous l'avez ouvert. Copiez votre texte, puis rechargez la page.");
      var tree = Writer.treeWith(r, parent, body.path(), body.text()).orElseThrow(() -> ApiException.conflict("Un dossier et un fichier ne peuvent pas porter le même nom."));
      if (parent != null && tree.equals(parent.getTree())) throw ApiException.invalid("Rien n'a changé.");
      var author = Pulls.ident(viewer.account());
      var commit = Writer.commit(r, tree, parent == null ? List.of() : List.of(parent), author, body.message());
      if (!Refs.move(r, Constants.R_HEADS + target, fresh ? null : parent, commit, author, "modification en ligne")) throw ApiException.conflict("La branche vient de changer. Réessayez.");
      return null;
    });
    sync.sync(repo.id(), viewer.account());
    return Map.of("branch", target);
  }
}
