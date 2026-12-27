package fr.sesame.account;

import fr.sesame.Core;
import fr.sesame.Events;
import fr.sesame.Events.Kind;
import fr.sesame.account.Sessions.Session;
import fr.sesame.account.Tickets.Purpose;
import fr.sesame.crypto.Crypto;
import fr.sesame.oidc.Clients;
import fr.sesame.web.Caller;
import fr.sesame.web.Problem;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.DefaultValue;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.Context;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jdbi.v3.core.Handle;

@Path("/api/admin")
public final class AdminResource {
  private final Core core;

  public AdminResource(Core core) { this.core = core; }

  private Session reader(HttpServletRequest r) { return allowed(Sessions.required(core, Caller.of(core, r))); }
  private Session writer(HttpServletRequest r) { return allowed(Sessions.sensitive(core, Caller.of(core, r))); }

  private static Session allowed(Session s) {
    if (!s.admin()) throw new Problem(403, "FORBIDDEN", "Réservé à l'administration.");
    return s;
  }

  // Personnes

  @GET @Path("users")
  public List<Map<String, Object>> users(@Context HttpServletRequest r) {
    reader(r);
    return core.db().withHandle(h -> {
      var strong = h.createQuery("SELECT user_id FROM totp WHERE confirmed UNION SELECT user_id FROM passkeys").mapTo(UUID.class).set();
      var seen = h.createQuery("SELECT user_id, max(seen_at) AS seen FROM sessions GROUP BY user_id").reduceRows(new java.util.HashMap<UUID, Long>(), (m, row) -> { m.put(row.getColumn("user_id", UUID.class), row.getColumn("seen", java.time.Instant.class).toEpochMilli()); return m; });
      return Users.all(h).stream().map(u -> {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", u.id());
        m.put("name", u.name());
        m.put("email", u.email());
        m.put("admin", u.admin());
        m.put("disabled", u.disabled());
        m.put("groups", u.groups());
        m.put("second", strong.contains(u.id()));
        m.put("pending", u.password() == null && !strong.contains(u.id()));
        m.put("seenAt", seen.get(u.id()));
        return m;
      }).toList();
    });
  }

  record Person(String name, String email, boolean admin, boolean disabled, List<String> groups) {}

  @POST @Path("users")
  public Map<String, Object> invite(@Context HttpServletRequest r, Person p) {
    Session s = writer(r);
    return core.db().inTransaction(h -> {
      UUID id = Users.create(h, core, p.email, p.name, null, p.admin);
      join(h, id, p.groups);
      Events.add(h, core, Kind.USER_CREATED, id, s.userId(), null, Caller.of(core, r), null);
      return Map.of("id", id, "link", link(h, id, Duration.ofDays(7)));
    });
  }

  private String link(Handle h, UUID user, Duration life) {
    // Un nouveau lien annule les précédents.
    h.createUpdate("DELETE FROM tickets WHERE user_id = :user AND purpose = 'LINK'").bind("user", user).execute();
    return core.address() + "/bienvenue#" + Tickets.create(h, core, Purpose.LINK, user, life);
  }

  private static void join(Handle h, UUID user, List<String> groups) {
    h.createUpdate("DELETE FROM members WHERE user_id = :user").bind("user", user).execute();
    if (groups != null) h.createUpdate("INSERT INTO members (group_id, user_id) SELECT id, :user FROM groups WHERE name = ANY(:names)").bind("user", user).bind("names", groups.toArray(String[]::new)).execute();
  }

  @PUT @Path("users/{id}")
  public void change(@Context HttpServletRequest r, @PathParam("id") UUID id, Person p) {
    Session s = writer(r);
    // Il reste ainsi toujours au moins une personne à l'administration : celle qui agit.
    if (id.equals(s.userId()) && (!p.admin || p.disabled)) throw Problem.invalid("Vous ne pouvez pas vous retirer vous-même de l'administration.");
    core.db().useTransaction(h -> {
      var before = Users.byId(h, id).orElseThrow(AdminResource::nobody);
      if (Users.byEmail(h, Users.email(p.email)).filter(u -> !u.id().equals(id)).isPresent()) throw new Problem(409, "EXISTS", "Un compte utilise déjà cette adresse.");
      h.createUpdate("UPDATE users SET name = :name, email = :email, admin = :admin, disabled = :disabled WHERE id = :id").bind("name", Users.name(p.name)).bind("email", Users.email(p.email)).bind("admin", p.admin).bind("disabled", p.disabled).bind("id", id).execute();
      join(h, id, p.groups);
      if (p.disabled && !before.disabled()) Sessions.endEverything(h, core.now(), id);
      Events.add(h, core, Kind.USER_CHANGED, id, s.userId(), null, Caller.of(core, r), p.disabled == before.disabled() ? null : p.disabled ? "désactivé" : "réactivé");
    });
  }

  @DELETE @Path("users/{id}")
  public void delete(@Context HttpServletRequest r, @PathParam("id") UUID id) {
    Session s = writer(r);
    if (id.equals(s.userId())) throw Problem.invalid("Vous ne pouvez pas supprimer votre propre compte.");
    core.db().useTransaction(h -> {
      var user = Users.byId(h, id).orElseThrow(AdminResource::nobody);
      Sessions.endEverything(h, core.now(), id);
      h.createUpdate("DELETE FROM users WHERE id = :id").bind("id", id).execute();
      Events.add(h, core, Kind.USER_DELETED, id, s.userId(), null, Caller.of(core, r), user.email());
    });
  }

  @POST @Path("users/{id}/link")
  public Map<String, Object> renewLink(@Context HttpServletRequest r, @PathParam("id") UUID id) {
    Session s = writer(r);
    return core.db().inTransaction(h -> {
      Users.byId(h, id).orElseThrow(AdminResource::nobody);
      Events.add(h, core, Kind.LINK_CREATED, id, s.userId(), null, Caller.of(core, r), null);
      return Map.of("link", link(h, id, Duration.ofDays(1)));
    });
  }

  /** Téléphone perdu, codes de secours aussi. */
  @DELETE @Path("users/{id}/factors")
  public void resetFactors(@Context HttpServletRequest r, @PathParam("id") UUID id) {
    Session s = writer(r);
    core.db().useTransaction(h -> {
      Users.byId(h, id).orElseThrow(AdminResource::nobody);
      Factors.removeTotp(h, id);
      h.createUpdate("DELETE FROM passkeys WHERE user_id = :id").bind("id", id).execute();
      Sessions.endEverything(h, core.now(), id);
      Events.add(h, core, Kind.FACTORS_RESET, id, s.userId(), null, Caller.of(core, r), null);
    });
  }

  private static Problem nobody() { return Problem.missing("Ce compte n'existe plus."); }

  // Groupes

  @GET @Path("groups")
  public List<Map<String, Object>> groups(@Context HttpServletRequest r) {
    reader(r);
    return core.db().withHandle(h -> h.createQuery("SELECT g.id, g.name, count(m.user_id) AS members FROM groups g LEFT JOIN members m ON m.group_id = g.id GROUP BY g.id ORDER BY lower(g.name)").mapToMap().list());
  }

  record Group(String name) {}

  @POST @Path("groups")
  public void addGroup(@Context HttpServletRequest r, Group g) {
    Session s = writer(r);
    String name = Users.name(g.name);
    core.db().useTransaction(h -> {
      if (h.createUpdate("INSERT INTO groups (id, name) VALUES (gen_random_uuid(), :name) ON CONFLICT DO NOTHING").bind("name", name).execute() == 0) throw new Problem(409, "EXISTS", "Ce groupe existe déjà.");
      Events.add(h, core, Kind.GROUP_CHANGED, null, s.userId(), null, Caller.of(core, r), "création de " + name);
    });
  }

  @DELETE @Path("groups/{id}")
  public void removeGroup(@Context HttpServletRequest r, @PathParam("id") UUID id) {
    Session s = writer(r);
    core.db().useTransaction(h -> {
      String name = h.createQuery("DELETE FROM groups WHERE id = :id RETURNING name").bind("id", id).mapTo(String.class).findOne().orElseThrow(() -> Problem.missing("Ce groupe n'existe plus."));
      Events.add(h, core, Kind.GROUP_CHANGED, null, s.userId(), null, Caller.of(core, r), "suppression de " + name);
    });
  }

  // Applications

  @GET @Path("clients")
  public List<Map<String, Object>> clients(@Context HttpServletRequest r) {
    reader(r);
    return core.db().withHandle(h -> h.createQuery("SELECT * FROM clients ORDER BY lower(name)").mapTo(Clients.Client.class).list().stream().map(c -> {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("id", c.id());
      m.put("name", c.name());
      m.put("secret", c.secret() != null);
      m.put("redirectUris", c.redirectUris());
      m.put("logoutUris", c.logoutUris());
      m.put("noticeUri", c.noticeUri());
      m.put("audience", c.audience());
      m.put("service", c.service());
      m.put("device", c.device());
      m.put("trusted", c.trusted());
      m.put("strong", c.strong());
      m.put("everyone", c.everyone());
      m.put("groups", h.createQuery("SELECT g.name FROM client_groups cg JOIN groups g ON g.id = cg.group_id WHERE cg.client_id = :id ORDER BY g.name").bind("id", c.id()).mapTo(String.class).list());
      return m;
    }).toList());
  }

  public record Application(String name, boolean secret, List<String> redirectUris, List<String> logoutUris, String noticeUri, String audience, boolean service, boolean device, boolean trusted, boolean strong, boolean everyone, List<String> groups) {
    public Application {
      redirectUris = clean(redirectUris);
      logoutUris = clean(logoutUris);
      noticeUri = noticeUri == null || noticeUri.isBlank() ? null : noticeUri.strip();
      audience = audience == null || audience.isBlank() ? null : audience.strip();
      groups = groups == null ? List.of() : groups;
    }

    private static List<String> clean(List<String> l) { return l == null ? List.of() : l.stream().map(String::strip).filter(x -> !x.isEmpty()).distinct().toList(); }

    void check() {
      Users.name(name);
      if (redirectUris.size() > 50 || logoutUris.size() > 50) throw Problem.invalid("Cinquante adresses au plus.");
      for (String u : redirectUris) refuse(u);
      for (String u : logoutUris) refuse(u);
      if (noticeUri != null) { refuse(noticeUri); if (!noticeUri.startsWith("http")) throw Problem.invalid("L'annonce de déconnexion demande une adresse https."); }
      if (redirectUris.isEmpty() && !service && !device) throw Problem.invalid("Indiquez au moins une adresse de retour.");
      if (service && !secret) throw Problem.invalid("Une application qui agit en son propre nom doit avoir un secret.");
    }

    private static void refuse(String address) {
      String problem = Clients.problem(address);
      if (problem != null) throw Problem.invalid(address + " : " + problem + ".");
    }
  }

  @POST @Path("clients")
  public Map<String, Object> addClient(@Context HttpServletRequest r, Application a) {
    Session s = writer(r);
    a.check();
    String secret = a.secret ? Crypto.token() : null, id = Crypto.base64(Crypto.random(12));
    core.db().useTransaction(h -> { saveClient(h, core, id, secret, a); Events.add(h, core, Kind.CLIENT_CREATED, null, s.userId(), id, Caller.of(core, r), a.name); });
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("id", id);
    out.put("secret", secret);
    return out;
  }

  public static void saveClient(Handle h, Core core, String id, String secret, Application a) {
    h.createUpdate("""
      INSERT INTO clients (id, name, secret, redirect_uris, logout_uris, notice_uri, audience, service, device, trusted, strong, everyone, created_at)
      VALUES (:id, :name, :secret, :redirects, :logouts, :notice, :audience, :service, :device, :trusted, :strong, :everyone, :now)
      ON CONFLICT (id) DO UPDATE SET name = :name, redirect_uris = :redirects, logout_uris = :logouts, notice_uri = :notice, audience = :audience, service = :service, device = :device, trusted = :trusted, strong = :strong, everyone = :everyone""")
      .bind("id", id).bind("name", Users.name(a.name)).bind("secret", secret == null ? null : Crypto.hash(secret)).bind("redirects", a.redirectUris.toArray(String[]::new)).bind("logouts", a.logoutUris.toArray(String[]::new)).bind("notice", a.noticeUri).bind("audience", a.audience)
      .bind("service", a.service).bind("device", a.device).bind("trusted", a.trusted).bind("strong", a.strong).bind("everyone", a.everyone).bind("now", core.now()).execute();
    h.createUpdate("DELETE FROM client_groups WHERE client_id = :id").bind("id", id).execute();
    h.createUpdate("INSERT INTO client_groups (client_id, group_id) SELECT :id, id FROM groups WHERE name = ANY(:names)").bind("id", id).bind("names", a.groups.toArray(String[]::new)).execute();
  }

  @PUT @Path("clients/{id}")
  public void changeClient(@Context HttpServletRequest r, @PathParam("id") String id, Application a) {
    Session s = writer(r);
    a.check();
    core.db().useTransaction(h -> {
      var before = Clients.find(h, id).orElseThrow(AdminResource::noClient);
      if (before.secret() == null && a.service) throw Problem.invalid("Une application sans secret ne peut pas agir en son propre nom.");
      saveClient(h, core, id, null, a);
      Events.add(h, core, Kind.CLIENT_CHANGED, null, s.userId(), id, Caller.of(core, r), null);
    });
  }

  @POST @Path("clients/{id}/secret")
  public Map<String, Object> renewSecret(@Context HttpServletRequest r, @PathParam("id") String id) {
    Session s = writer(r);
    String secret = Crypto.token();
    core.db().useTransaction(h -> {
      if (h.createUpdate("UPDATE clients SET secret = :secret WHERE id = :id AND secret IS NOT NULL").bind("secret", Crypto.hash(secret)).bind("id", id).execute() == 0) throw noClient();
      Events.add(h, core, Kind.SECRET_RENEWED, null, s.userId(), id, Caller.of(core, r), null);
    });
    return Map.of("id", id, "secret", secret);
  }

  @DELETE @Path("clients/{id}")
  public void removeClient(@Context HttpServletRequest r, @PathParam("id") String id) {
    Session s = writer(r);
    core.db().useTransaction(h -> {
      String name = h.createQuery("DELETE FROM clients WHERE id = :id RETURNING name").bind("id", id).mapTo(String.class).findOne().orElseThrow(AdminResource::noClient);
      Events.add(h, core, Kind.CLIENT_DELETED, null, s.userId(), id, Caller.of(core, r), name);
    });
  }

  private static Problem noClient() { return Problem.missing("Cette application n'existe plus."); }

  // Sécurité

  @GET @Path("events")
  public List<Map<String, Object>> events(@Context HttpServletRequest r, @QueryParam("before") @DefaultValue("9223372036854775807") long before, @QueryParam("user") UUID user) {
    reader(r);
    return core.db().withHandle(h -> AccountResource.events(h, "true", user, before, 100));
  }

  @POST @Path("keys")
  public void renewKeys(@Context HttpServletRequest r) {
    Session s = writer(r);
    core.db().useTransaction(h -> { core.keys().renewNow(h); Events.add(h, core, Kind.KEYS_RENEWED, null, s.userId(), null, Caller.of(core, r), null); });
  }
}
