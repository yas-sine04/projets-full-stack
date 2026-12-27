package fr.enclume.code;

import fr.enclume.Settings;
import fr.enclume.account.Account;
import fr.enclume.account.Accounts;
import fr.enclume.account.Viewer;
import fr.enclume.git.GitStore;
import fr.enclume.git.Refs;
import fr.enclume.repo.Repo;
import fr.enclume.repo.Repositories;
import fr.enclume.repo.Role;
import fr.enclume.ticket.PullSync;
import fr.enclume.ticket.Pulls;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Collection;
import java.util.regex.Pattern;
import org.eclipse.jgit.errors.RepositoryNotFoundException;
import org.eclipse.jgit.http.server.GitServlet;
import org.eclipse.jgit.http.server.resolver.AsIsFileService;
import org.eclipse.jgit.lib.Constants;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.transport.ReceiveCommand;
import org.eclipse.jgit.transport.ReceivePack;
import org.eclipse.jgit.transport.UploadPack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.filter.OncePerRequestFilter;

/** « git clone », « git fetch » et « git push » par HTTP. */
@Configuration
class GitTransport {
  private static final Logger LOG = LoggerFactory.getLogger(GitTransport.class);
  private static final String REPO = "enclume.repo";
  private static final String ACCOUNT = "enclume.account";
  private static final Pattern PATH = Pattern.compile("/git/([^/]+)/([^/]+?)(?:\\.git)?/(info/refs|git-upload-pack|git-receive-pack)");
  private static final int MAX_COMMANDS = 200;

  private final Settings settings;
  private final Accounts accounts;
  private final Repositories repositories;
  private final GitStore git;
  private final PullSync sync;

  GitTransport(Settings settings, Accounts accounts, Repositories repositories, GitStore git, PullSync sync) {
    this.settings = settings;
    this.accounts = accounts;
    this.repositories = repositories;
    this.git = git;
    this.sync = sync;
  }

  /** L'accès est décidé ici, avant que JGit ne lise quoi que ce soit. */
  @Bean
  FilterRegistrationBean<OncePerRequestFilter> gitAccess() {
    var filter = new FilterRegistrationBean<OncePerRequestFilter>(new OncePerRequestFilter() {
      @Override
      protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws ServletException, IOException {
        var path = PATH.matcher(request.getRequestURI());
        if (!path.matches()) {
          response.sendError(404);
          return;
        }
        boolean push = path.group(3).equals("git-receive-pack") || "git-receive-pack".equals(request.getParameter("service"));
        var viewer = viewer(request.getHeader("Authorization"));
        if (viewer == null) {
          challenge(response);
          return;
        }
        var repo = repositories.find(viewer, path.group(1), path.group(2));
        if (viewer.account() == null && (push || repo.isEmpty())) {
          challenge(response);
          return;
        }
        if (repo.isEmpty()) {
          response.sendError(404);
          return;
        }
        if (push && !(repo.get().allows(Role.WRITE) && viewer.canWrite())) {
          response.sendError(403);
          return;
        }
        request.setAttribute(REPO, repo.get());
        request.setAttribute(ACCOUNT, viewer.account());
        chain.doFilter(request, response);
      }
    });
    filter.addUrlPatterns("/git/*");
    return filter;
  }

  private static void challenge(HttpServletResponse response) throws IOException {
    response.setHeader("WWW-Authenticate", "Basic realm=\"Enclume\", charset=\"UTF-8\"");
    response.sendError(401);
  }

  /** Identifiant et jeton d'accès. null si l'en-tête est présent mais faux. */
  private Viewer viewer(String header) {
    if (header == null) return Viewer.ANONYMOUS;
    if (!header.regionMatches(true, 0, "Basic ", 0, 6)) return null;
    try {
      var pair = new String(Base64.getDecoder().decode(header.substring(6).strip()), StandardCharsets.UTF_8).split(":", 2);
      return pair.length < 2 ? null : accounts.byToken(pair[1]).filter(v -> v.account().username().equalsIgnoreCase(pair[0])).orElse(null);
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  @Bean
  ServletRegistrationBean<GitServlet> gitServlet() {
    var servlet = new GitServlet();
    servlet.setAsIsFileService(AsIsFileService.DISABLED);
    servlet.setRepositoryResolver((request, name) -> {
      try {
        return git.open(((Repo) request.getAttribute(REPO)).id());
      } catch (IOException e) {
        throw new RepositoryNotFoundException(name, e);
      }
    });
    servlet.setUploadPackFactory((HttpServletRequest request, Repository repository) -> {
      var pack = new UploadPack(repository);
      pack.setTimeout(300);
      return pack;
    });
    servlet.setReceivePackFactory((HttpServletRequest request, Repository repository) -> receive(request, repository));
    var registration = new ServletRegistrationBean<>(servlet, "/git/*");
    registration.setLoadOnStartup(1);
    return registration;
  }

  private ReceivePack receive(HttpServletRequest request, Repository repository) {
    var repo = (Repo) request.getAttribute(REPO);
    var account = (Account) request.getAttribute(ACCOUNT);
    var url = request.getScheme() + "://" + request.getHeader("Host") + "/" + repo.fullName();
    var pack = new ReceivePack(repository);
    long limit = settings.maxPushMegabytes() * 1_048_576L;
    pack.setMaxPackSizeLimit(limit);
    pack.setMaxObjectSizeLimit(limit);
    pack.setCheckReceivedObjects(true);
    pack.setAtomic(true);
    pack.setTimeout(300);
    pack.setRefLogIdent(Pulls.ident(account));
    pack.setPreReceiveHook((p, commands) -> check(repo, repository, commands));
    pack.setPostReceiveHook((p, commands) -> {
      try {
        sync.sync(repo.id(), account);
      } catch (RuntimeException e) {
        // Les commits sont enregistrés. Leurs conséquences seront reprises par la synchronisation périodique.
        LOG.error("Synchronisation après envoi, dépôt {}", repo.id(), e);
      }
      for (var command : commands) {
        var branch = command.getRefName().startsWith(Constants.R_HEADS) ? command.getRefName().substring(Constants.R_HEADS.length()) : null;
        if (command.getType() == ReceiveCommand.Type.CREATE && branch != null && !branch.equals(repo.defaultBranch())) {
          p.sendMessage("");
          p.sendMessage("Ouvrir une demande de fusion pour " + branch + " :");
          p.sendMessage("  " + url + "/fusions/nouvelle?source=" + java.net.URLEncoder.encode(branch, StandardCharsets.UTF_8));
          p.sendMessage("");
        }
      }
    });
    return pack;
  }

  private void check(Repo repo, Repository repository, Collection<ReceiveCommand> commands) {
    if (commands.size() > MAX_COMMANDS) commands.forEach(c -> reject(c, "trop de références à la fois"));
    for (var command : commands) {
      if (command.getResult() != ReceiveCommand.Result.NOT_ATTEMPTED) continue;
      var name = command.getRefName();
      if (name.startsWith(Constants.R_TAGS)) continue;
      if (!name.startsWith(Constants.R_HEADS)) {
        reject(command, "seules les branches et les étiquettes sont acceptées");
        continue;
      }
      var branch = name.substring(Constants.R_HEADS.length());
      if (!Refs.validBranch(branch)) reject(command, "nom de branche refusé");
      else if (command.getType() == ReceiveCommand.Type.DELETE && branch.equals(repo.defaultBranch())) reject(command, "la branche par défaut ne peut pas être supprimée");
      // Créer une branche protégée est permis : c'est le premier envoi.
      else if (command.getType() != ReceiveCommand.Type.CREATE && repositories.protection(repo.id(), branch).isPresent()) reject(command, "branche protégée, passez par une demande de fusion");
    }
  }

  private static void reject(ReceiveCommand command, String reason) {
    command.setResult(ReceiveCommand.Result.REJECTED_OTHER_REASON, reason);
  }
}
