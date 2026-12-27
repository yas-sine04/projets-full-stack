package fr.pli.web;

import com.fasterxml.jackson.databind.JsonNode;
import fr.pli.Db;
import fr.pli.Settings;
import fr.pli.mail.Accounts;
import fr.pli.mail.Mailbox;
import fr.pli.mail.Post;
import fr.pli.mail.Problem;
import fr.pli.mime.Address;
import fr.pli.mime.Composer;
import fr.pli.mime.Html;
import fr.pli.mime.Message;
import fr.pli.mime.Part;
import fr.pli.web.WebServer.Request;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** Lire, ranger, chercher, écrire. */
final class MailApi {
  private static final int PAGE = 50;
  private static final Set<String> IMAGES = Set.of("image/png", "image/jpeg", "image/gif", "image/webp");
  private static final Pattern TERM = Pattern.compile("(?i)(?:(de|a|à|sujet|dans|avec|avant|apres|après|est):)?(\"[^\"]*\"|\\S+)");
  private final Settings settings;
  private final Db db;
  private final Mailbox mailbox;
  private final Accounts accounts;
  private final Post post;

  MailApi(Settings settings, Db db, Mailbox mailbox, Accounts accounts, Post post) { this.settings = settings; this.db = db; this.mailbox = mailbox; this.accounts = accounts; this.post = post; }

  void add(WebServer w) {
    w.route("GET", "folders", false, this::folders);
    w.route("POST", "folders", false, r -> Map.of("id", mailbox.createFolder(r.who.id(), r.text("name"))));
    w.route("PUT", "folders/*", false, r -> { mailbox.renameFolder(r.who.id(), r.id(1), r.text("name")); return WebServer.NOTHING; });
    w.route("DELETE", "folders/*", false, r -> { mailbox.deleteFolder(r.who.id(), r.id(1)); return WebServer.NOTHING; });
    w.route("POST", "folders/*/empty", false, this::empty);
    w.route("GET", "threads", false, this::threads);
    w.route("GET", "threads/*", false, this::thread);
    w.route("POST", "threads/actions", false, this::act);
    w.route("GET", "messages/*", false, r -> { var all = messages(r.who.id(), "m.id = ?", r.id(1)); if (all.isEmpty()) throw Problem.missing("Ce message n'existe plus."); return all.getFirst(); });
    w.route("GET", "messages/*/html", false, this::html);
    w.route("GET", "messages/*/source", false, r -> bytes(r, raw(r.who.id(), r.id(1)), "text/plain; charset=utf-8", "message.eml", true));
    w.route("GET", "messages/*/parts/*", false, this::part);
    w.route("POST", "messages/*/images", false, r -> { var m = new Message(raw(r.who.id(), r.id(1))); db.run("INSERT INTO contacts (account, address, name, uses, images) VALUES (?, ?, ?, 0, true) ON CONFLICT (account, address) DO UPDATE SET images = true", r.who.id(), Accounts.normal(m.from().email()), m.from().name()); return WebServer.NOTHING; });
    w.route("POST", "uploads", false, this::upload);
    w.route("POST", "drafts", false, this::draft);
    w.route("POST", "send", false, this::send);
    w.route("POST", "send/*/undo", false, r -> { post.undo(r.who.id(), r.id(1)); return WebServer.NOTHING; });
    w.route("GET", "contacts", false, this::contacts);
  }

  private Object folders(Request r) {
    var counts = new HashMap<Long, long[]>();
    db.list("SELECT folder, count(*), count(*) FILTER (WHERE NOT '\\Seen' = ANY (flags)) FROM messages WHERE account = ? GROUP BY 1", x -> counts.put(x.getLong(1), new long[] {x.getLong(2), x.getLong(3)}), r.who.id());
    return mailbox.folders(r.who.id()).stream().map(f -> { var c = counts.getOrDefault(f.id(), new long[2]); var m = new LinkedHashMap<String, Object>(); m.put("id", f.id()); m.put("name", f.role() != null && f.role().equals("inbox") ? "Réception" : f.name()); m.put("role", f.role()); m.put("total", c[0]); m.put("unread", c[1]); return m; }).toList();
  }
  private Object empty(Request r) {
    var f = mailbox.folder(r.who.id(), r.id(1));
    if (!Set.of("trash", "junk").contains(f.role() == null ? "" : f.role())) throw Problem.bad("Seuls la corbeille et les indésirables se vident.");
    mailbox.change(r.who.id(), (tx, v) -> { Mailbox.delete(tx, v, r.who.id(), tx.list("SELECT id FROM messages WHERE folder = ?", x -> x.getLong(1), f.id())); return null; });
    return WebServer.NOTHING;
  }

  // Conversations

  private record Line(long thread, long id, long folder, String role, List<String> flags, Instant at, String subject, String fromName, String from, String recipients, String snippet, int attachments) {}

  /** Une page de conversations d'un dossier, ou d'une recherche. next : de quoi demander la suivante. */
  private Object threads(Request r) {
    long account = r.who.id();
    var args = new ArrayList<Object>(List.of(account));
    var where = new StringBuilder("m.account = ?");
    var q = r.query("q");
    boolean everywhere = false;
    Long folder = null;
    if (q != null && !q.isBlank()) everywhere = search(account, q, where, args);
    else {
      try { folder = mailbox.folder(account, Long.parseLong(String.valueOf(r.query("folder")))).id(); } catch (NumberFormatException e) { throw Problem.bad("Il faut un dossier ou une recherche."); }
      where.append(" AND m.folder = ?");
      args.add(folder);
      if ("1".equals(r.query("unread"))) where.append(" AND NOT '\\Seen' = ANY (m.flags)");
    }
    var having = "";
    if (r.query("before") != null) {
      var cut = r.query("before").split("~");
      try { var t = OffsetDateTime.parse(cut[0]); long id = Long.parseLong(cut[1]); having = " HAVING (max(m.received), m.thread) < (?, ?)"; args.add(t); args.add(id); } catch (DateTimeParseException | NumberFormatException | IndexOutOfBoundsException e) { throw Problem.bad("Suite illisible."); }
    }
    record Top(long thread, OffsetDateTime last) {}
    var top = db.list("SELECT m.thread, max(m.received) AS last FROM messages m JOIN contents c ON c.id = m.content JOIN folders f ON f.id = m.folder WHERE " + where + " GROUP BY m.thread" + having + " ORDER BY 2 DESC, 1 DESC LIMIT " + (PAGE + 1), x -> new Top(x.getLong(1), x.getObject(2, OffsetDateTime.class)), args.toArray());
    boolean more = top.size() > PAGE;
    if (more) top = top.subList(0, PAGE);
    var lines = new HashMap<Long, List<Line>>();
    db.list("""
        SELECT m.*, f.role, c.subject, c.from_name, c.from_address, left(c.recipients, 300) AS recipients, left(c.body, 400) AS snippet, c.attachments
        FROM messages m JOIN folders f ON f.id = m.folder JOIN contents c ON c.id = m.content WHERE m.account = ? AND m.thread = ANY (?) ORDER BY m.received, m.id""",
        x -> lines.computeIfAbsent(x.getLong("thread"), k -> new ArrayList<>()).add(new Line(x.getLong("thread"), x.getLong("id"), x.getLong("folder"), x.getString("role"), Db.strings(x, "flags"), Db.instant(x, "received"), x.getString("subject"), x.getString("from_name"), x.getString("from_address"), x.getString("recipients"), x.getString("snippet"), x.getInt("attachments"))),
        account, top.stream().map(Top::thread).toArray(Long[]::new));
    var out = new ArrayList<Object>();
    for (var t : top) {
      var all = lines.get(t.thread);
      if (all == null) continue;
      var here = folder;
      // Ce qui a été jeté ne compte pas, sauf quand on regarde la corbeille.
      var shown = all.stream().filter(l -> here != null && l.folder == here || !hidden(l.role)).toList();
      if (shown.isEmpty()) shown = all;
      var last = shown.getLast();
      var m = new LinkedHashMap<String, Object>();
      m.put("id", t.thread);
      m.put("subject", shown.getFirst().subject);
      m.put("people", people(shown, r.who.email()));
      m.put("recipients", last.recipients);
      m.put("snippet", last.snippet.replaceAll("(?m)^>.*$", "").replaceAll("\\s+", " ").strip());
      m.put("at", t.last.toInstant().toEpochMilli());
      m.put("count", shown.size());
      m.put("unread", shown.stream().anyMatch(l -> !l.flags.contains(Mailbox.SEEN)));
      m.put("starred", shown.stream().anyMatch(l -> l.flags.contains(Mailbox.FLAGGED)));
      m.put("attachments", shown.stream().anyMatch(l -> l.attachments > 0));
      m.put("draft", shown.stream().filter(l -> "drafts".equals(l.role)).map(Line::id).findFirst().orElse(null));
      m.put("folders", shown.stream().map(Line::folder).distinct().toList());
      out.add(m);
    }
    var result = new HashMap<String, Object>();
    result.put("threads", out);
    result.put("next", more ? top.getLast().last + "~" + top.getLast().thread : null);
    result.put("everywhere", everywhere);
    return result;
  }
  private static boolean hidden(String role) { return "trash".equals(role) || "junk".equals(role); }
  private static List<Map<String, String>> people(List<Line> lines, String me) {
    var out = new LinkedHashMap<String, Map<String, String>>();
    for (var l : lines) out.putIfAbsent(l.from, Map.of("name", l.from.equalsIgnoreCase(me) ? "moi" : l.fromName == null ? l.from : l.fromName, "email", l.from));
    return List.copyOf(out.values());
  }

  /** « de:marie avec:piece facture » : des mots, et des précisions. Rend vrai si tous les dossiers sont fouillés. */
  private boolean search(long account, String q, StringBuilder where, List<Object> args) {
    boolean everywhere = true;
    var words = new ArrayList<String>();
    for (var m = TERM.matcher(q); m.find(); ) {
      String key = m.group(1) == null ? "" : java.text.Normalizer.normalize(m.group(1).toLowerCase(Locale.ROOT), java.text.Normalizer.Form.NFD).replaceAll("\\p{M}", ""), value = m.group(2).replace("\"", "").strip();
      if (value.isEmpty()) continue;
      switch (key) {
        case "de" -> like(where, args, "coalesce(c.from_name, '') || ' ' || c.from_address", value);
        case "a" -> like(where, args, "c.recipients", value);
        case "sujet" -> like(where, args, "c.subject", value);
        case "dans" -> { everywhere = false; like(where, args, "CASE f.role WHEN 'inbox' THEN 'Réception' ELSE f.name END", value); }
        case "avec" -> where.append(value.toLowerCase(Locale.ROOT).startsWith("pi") ? " AND c.attachments > 0" : " AND false");
        case "est" -> where.append(value.toLowerCase(Locale.ROOT).startsWith("non") ? " AND NOT '\\Seen' = ANY (m.flags)" : value.toLowerCase(Locale.ROOT).startsWith("suivi") ? " AND '\\Flagged' = ANY (m.flags)" : " AND false");
        case "avant", "apres" -> {
          try { args.add(LocalDate.parse(value).atStartOfDay(java.time.ZoneOffset.UTC).toOffsetDateTime()); where.append(" AND m.received ").append(key.equals("avant") ? "<" : ">=").append(" ?"); } catch (DateTimeParseException e) { throw Problem.bad("Écrivez la date ainsi : " + m.group(1) + ":2026-03-15"); }
        }
        default -> words.add(m.group(2).startsWith("\"") ? value : value.replaceAll("[^\\p{L}\\p{N}@._-]", " ").strip());
      }
    }
    for (var w : words) for (var piece : w.contains(" ") ? List.of(w) : List.of(w.split("[@._-]"))) {
      if (piece.isBlank()) continue;
      // Un mot commencé trouve ceux qui le continuent ; des guillemets veulent la phrase exacte.
      where.append(w.contains(" ") ? " AND c.words @@ phraseto_tsquery('courrier', ?)" : " AND c.words @@ (quote_literal(unaccent(lower(?))) || ':*')::tsquery");
      args.add(piece);
    }
    if (everywhere) where.append(" AND (f.role IS NULL OR f.role NOT IN ('trash', 'junk'))");
    return everywhere;
  }
  private static void like(StringBuilder where, List<Object> args, String what, String value) { where.append(" AND position(unaccent(lower(?)) IN unaccent(lower(").append(what).append("))) > 0"); args.add(value); }

  private Object thread(Request r) {
    var all = messages(r.who.id(), "m.thread = ?", r.id(1));
    if (all.isEmpty()) throw Problem.missing("Cette conversation n'existe plus.");
    var folder = r.query("folder");
    var shown = all.stream().filter(m -> String.valueOf(m.get("folder")).equals(folder) || !hidden((String) m.get("role"))).toList();
    return Map.of("id", r.id(1), "messages", shown.isEmpty() ? all : shown);
  }

  private record Stored(long id, long folder, String role, List<String> flags, Instant at, byte[] raw, String trust, String queue, boolean leaving, boolean images) {}
  private List<Map<String, Object>> messages(long account, String where, long id) {
    var out = new ArrayList<Map<String, Object>>();
    for (var s : db.list("""
        SELECT m.id, m.folder, m.flags, m.received, f.role, c.raw, c.trust, o.error, o.id IS NOT NULL AS leaving, coalesce(k.images, false) AS images
        FROM messages m JOIN folders f ON f.id = m.folder JOIN contents c ON c.id = m.content
        LEFT JOIN LATERAL (SELECT id, error FROM outbox WHERE message = m.id ORDER BY error NULLS LAST LIMIT 1) o ON true
        LEFT JOIN contacts k ON k.account = m.account AND k.address = lower(c.from_address)
        WHERE m.account = ? AND\s""" + where + " ORDER BY m.received, m.id LIMIT 500",
        x -> new Stored(x.getLong("id"), x.getLong("folder"), x.getString("role"), Db.strings(x, "flags"), Db.instant(x, "received"), x.getBytes("raw"), x.getString("trust"), x.getString("error"), x.getBoolean("leaving"), x.getBoolean("images")), account, id)) out.add(describe(s));
    return out;
  }
  private Map<String, Object> describe(Stored s) {
    var m = new Message(s.raw);
    var out = new LinkedHashMap<String, Object>();
    out.put("id", s.id);
    out.put("folder", s.folder);
    out.put("role", s.role);
    out.put("read", s.flags.contains(Mailbox.SEEN));
    out.put("starred", s.flags.contains(Mailbox.FLAGGED));
    out.put("answered", s.flags.contains(Mailbox.ANSWERED));
    out.put("at", (m.date() == null || "inbox".equals(s.role) ? s.at : m.date().toInstant()).toEpochMilli());
    out.put("subject", m.subject());
    out.put("from", address(m.from()));
    for (var h : List.of("To", "Cc", "Bcc", "Reply-To")) out.put(h.equals("Reply-To") ? "replyTo" : h.toLowerCase(Locale.ROOT), m.addresses(h).stream().map(MailApi::address).toList());
    out.put("text", m.readable());
    out.put("html", m.html != null);
    out.put("remote", m.html != null && Html.clean(m.html, false, Map.of()).remote());
    // Les images ne se chargent d'office que si l'adresse affichée est prouvée : sinon, n'importe qui l'emprunterait.
    out.put("images", s.images && s.trust != null && s.trust.contains("\"dmarc\":\"pass\""));
    out.put("attachments", m.attachments.stream().map(MailApi::attachment).toList());
    try { out.put("trust", s.trust == null ? null : WebServer.JSON.readTree(s.trust)); } catch (IOException e) { out.put("trust", null); }
    out.put("leaving", s.leaving);
    out.put("problem", s.queue);
    return out;
  }
  private static Map<String, Object> address(Address a) { var m = new LinkedHashMap<String, Object>(); m.put("name", a.name() == null || a.name().isBlank() ? null : a.name()); m.put("email", a.email()); return m; }
  private static Map<String, Object> attachment(Part p) {
    var type = p.major + "/" + p.minor;
    var name = p.filename() != null ? p.filename() : p.is("message/rfc822") ? "message.eml" : "piece-jointe";
    return Map.of("part", p.number.isEmpty() ? "0" : p.number, "name", name, "type", type, "size", p.encoding().equals("base64") ? p.size() / 78 * 57L + p.size() % 78 * 3 / 4 : p.size());
  }

  private byte[] raw(long account, long id) {
    var raw = db.one("SELECT c.raw FROM messages m JOIN contents c ON c.id = m.content WHERE m.account = ? AND m.id = ?", x -> x.getBytes(1), account, id);
    if (raw == null) throw Problem.missing("Ce message n'existe plus.");
    return raw;
  }

  /** Le corps HTML, nettoyé, pour un cadre isolé : ni script, ni formulaire, ni réseau hors des images acceptées. */
  private Object html(Request r) throws IOException {
    var m = new Message(raw(r.who.id(), r.id(1)));
    if (m.html == null) throw Problem.missing("Ce message n'a pas de mise en page.");
    boolean images = "1".equals(r.query("images"));
    var cid = new HashMap<String, String>();
    for (var p : m.inline) if (IMAGES.contains(p.major + "/" + p.minor)) cid.put(p.contentId(), "/api/messages/" + r.id(1) + "/parts/" + p.number + "?show=1");
    r.header("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; img-src 'self' data:" + (images ? " https: http:" : "") + "; form-action 'none'; base-uri 'none'; frame-ancestors 'self'; sandbox allow-same-origin allow-popups allow-popups-to-escape-sandbox");
    r.header("Content-Type", "text/html; charset=utf-8");
    r.header("Cache-Control", "no-store");
    r.x.getOutputStream().write(("<!doctype html><html lang=\"fr\"><meta charset=\"utf-8\"><title>Message</title><style>html{color-scheme:light;background:#fff}body{margin:0;padding:2px;font:15px/1.5 system-ui,sans-serif;color:#1b1f2a;overflow-wrap:anywhere}img{max-width:100%;height:auto}table{max-width:100%}pre{white-space:pre-wrap}blockquote{margin:0 0 0 .5em;padding-left:.8em;border-left:2px solid #c3c8d6}</style><body>" + Html.clean(m.html, images, cid).html()).getBytes(StandardCharsets.UTF_8));
    return null;
  }

  private Object part(Request r) throws IOException {
    var number = r.path.get(3);
    var root = Part.parse(raw(r.who.id(), r.id(1)));
    var p = number.equals("0") ? root : root.find(number);
    if (p == null) throw Problem.missing("Cette pièce jointe n'existe pas.");
    var type = p.major + "/" + p.minor;
    var name = p.filename() != null ? p.filename() : p.is("message/rfc822") ? "message.eml" : "piece-jointe";
    boolean show = "1".equals(r.query("show")) && IMAGES.contains(type);
    return bytes(r, p.content(), show ? type : "application/octet-stream", name, show);
  }
  private static Object bytes(Request r, byte[] data, String type, String name, boolean show) throws IOException {
    r.header("Content-Type", type);
    r.header("Content-Security-Policy", "default-src 'none'; sandbox");
    r.header("Cache-Control", "private, max-age=3600");
    r.header("Content-Disposition", (show ? "inline" : "attachment") + "; filename*=UTF-8''" + java.net.URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20"));
    r.x.setResponseContentLength(data.length);
    r.x.getOutputStream().write(data);
    return null;
  }

  // Ranger

  /** Agit sur des conversations. Ne touche que les messages du dossier regardé quand il s'agit de déplacer. */
  private Object act(Request r) throws IOException {
    long account = r.who.id();
    var threads = longs(r.body().path("threads"));
    var ids = longs(r.body().path("messages"));
    if (threads.isEmpty() && ids.isEmpty() && !r.text("action").equals("restore")) throw Problem.bad("Il faut au moins une conversation.");
    var action = r.text("action");
    var moved = r.body().path("moved");
    long target = r.body().path("to").asLong();
    Long folder = r.body().path("folder").isIntegralNumber() ? r.body().path("folder").asLong() : null;
    return mailbox.change(account, (tx, v) -> {
      record One(long id, long folder, String role) {}
      var all = tx.list("SELECT m.id, m.folder, f.role FROM messages m JOIN folders f ON f.id = m.folder WHERE m.account = ? AND (m.thread = ANY (?) OR m.id = ANY (?)) ORDER BY m.received", x -> new One(x.getLong(1), x.getLong(2), x.getString(3)), account, threads.toArray(Long[]::new), ids.toArray(Long[]::new));
      var every = all.stream().map(One::id).toList();
      switch (action) {
        case "read" -> Mailbox.flag(tx, v, account, every, List.of(Mailbox.SEEN), List.of());
        case "unread" -> Mailbox.flag(tx, v, account, all.isEmpty() ? List.of() : List.of(every.getLast()), List.of(), List.of(Mailbox.SEEN));
        case "star" -> Mailbox.flag(tx, v, account, all.isEmpty() ? List.of() : List.of(every.getLast()), List.of(Mailbox.FLAGGED), List.of());
        case "unstar" -> Mailbox.flag(tx, v, account, every, List.of(), List.of(Mailbox.FLAGGED));
        case "move" -> {
          var to = tx.one("SELECT id, role FROM folders WHERE account = ? AND id = ?", x -> new Object[] {x.getLong(1), x.getString(2)}, account, target);
          if (to == null) throw Problem.missing("Ce dossier n'existe pas.");
          if (Set.of("drafts", "sent").contains(to[1] == null ? "" : to[1])) throw Problem.bad("On ne range pas de messages ici.");
          // Archiver une conversation ne déplace pas les réponses envoyées ; la jeter emporte tout.
          var chosen = all.stream().filter(o -> folder == null ? !hidden(o.role) || !ids.isEmpty() : o.folder == folder || "trash".equals(to[1]) && !hidden(o.role)).filter(o -> "trash".equals(to[1]) || o.role == null || !Set.of("sent", "drafts").contains(o.role)).filter(o -> o.folder != (long) to[0]).toList();
          Mailbox.move(tx, v, account, chosen.stream().map(One::id).toList(), (long) to[0]);
          if ("junk".equals(to[1])) Mailbox.flag(tx, v, account, chosen.stream().map(One::id).toList(), List.of(Mailbox.SEEN), List.of());
          // De quoi annuler : d'où vient chaque message.
          return Map.of("moved", chosen.stream().map(o -> Map.of("id", o.id, "folder", o.folder)).toList());
        }
        case "restore" -> {
          for (var m : moved) {
            long back = m.path("folder").asLong();
            if (tx.one("SELECT 1 FROM folders WHERE account = ? AND id = ?", x -> 1, account, back) != null) Mailbox.move(tx, v, account, List.of(m.path("id").asLong()), back);
          }
        }
        case "delete" -> {
          var gone = all.stream().filter(o -> hidden(o.role) || "drafts".equals(o.role)).map(One::id).toList();
          Mailbox.delete(tx, v, account, gone);
        }
        default -> throw Problem.bad("Action inconnue.");
      }
      return WebServer.NOTHING;
    });
  }
  private static List<Long> longs(JsonNode n) { var out = new ArrayList<Long>(); for (var x : n) if (x.isIntegralNumber() && out.size() < 1000) out.add(x.asLong()); return out; }

  // Écrire

  private Object upload(Request r) throws IOException {
    var header = r.x.getRequestHeaders().getFirst("X-File-Name");
    if (header == null) throw Problem.bad("Il manque le nom du fichier.");
    String name, type = r.x.getRequestHeaders().getFirst("X-File-Type");
    try { name = URLDecoder.decode(header, StandardCharsets.UTF_8); } catch (IllegalArgumentException e) { throw Problem.bad("Nom de fichier illisible."); }
    name = name.replaceAll("\\p{Cntrl}|[/\\\\]", "").strip();
    if (name.isEmpty()) name = "fichier";
    var data = r.x.getInputStream().readAllBytes();
    if (data.length * 1.37 > settings.maxMessage()) throw new Problem(413, "TOO_BIG", "Ce fichier est trop gros pour un message.");
    if (db.one("SELECT coalesce(sum(length(data)), 0) FROM uploads WHERE account = ?", x -> x.getLong(1), r.who.id()) + data.length > 10L * settings.maxMessage()) throw new Problem(413, "TOO_BIG", "Trop de fichiers en attente.");
    var id = db.one("INSERT INTO uploads (account, name, type, data) VALUES (?, ?, ?, ?) RETURNING id", x -> x.getString(1), r.who.id(), name.length() > 200 ? name.substring(name.length() - 200) : name, type == null ? "application/octet-stream" : type, data);
    return Map.of("upload", id, "name", name, "size", data.length);
  }

  private record Letter(byte[] raw, String sender, Set<String> recipients, Long draft, Long answered) {}

  /** Compose le message décrit par la page. strict : pour l'envoyer, donc sans adresse douteuse. */
  private Letter letter(Request r, boolean strict) throws IOException {
    long account = r.who.id();
    var b = r.body();
    var from = r.text("from").isEmpty() ? r.who.email() : Accounts.normal(r.text("from"));
    if (!accounts.owns(account, from)) throw new Problem(403, "NOT_YOURS", "Cette adresse n'est pas la vôtre.");
    var domain = from.substring(from.lastIndexOf('@') + 1);
    Long draft = b.path("draft").isIntegralNumber() ? b.path("draft").asLong() : null, reply = b.path("replyTo").isIntegralNumber() ? b.path("replyTo").asLong() : null;
    var refs = new ArrayList<String>();
    String parent = null;
    if (reply != null) {
      var m = new Message(raw(account, reply));
      refs.addAll(m.references());
      if (m.id() != null) { parent = m.id(); refs.remove(parent); refs.add(parent); }
    } else if (draft != null) {
      // Un brouillon rouvert sait encore à quoi il répondait.
      var kept = db.one("SELECT c.refs FROM messages m JOIN contents c ON c.id = m.content WHERE m.account = ? AND m.id = ?", x -> Db.strings(x, "refs"), account, draft);
      if (kept != null && !kept.isEmpty()) { refs.addAll(kept); parent = refs.getLast(); }
    }
    var c = new Composer().date(Instant.now()).addresses("From", List.of(new Address(r.who.name(), from.substring(0, from.lastIndexOf('@')), domain)));
    var recipients = new LinkedHashSet<String>();
    for (var h : List.of("To", "Cc", "Bcc")) {
      var text = r.text(h.toLowerCase(Locale.ROOT));
      if (text.length() > 20_000) throw Problem.bad("Trop de destinataires.");
      var list = Address.list(text);
      if (strict) for (var a : list) { if (!Address.valid(a.email())) throw Problem.bad("L'adresse « " + a.email() + " » n'est pas valide."); recipients.add(a.email()); }
      if (!list.isEmpty()) c.addresses(h, list);
    }
    c.subject(r.text("subject").length() > 500 ? r.text("subject").substring(0, 500) : r.text("subject")).header("Message-ID", "<" + Composer.newId(domain) + ">");
    if (parent != null) c.ids("In-Reply-To", List.of(parent)).ids("References", refs);
    c.header("User-Agent", "Pli").text(r.text("text"));
    long size = r.text("text").length();
    for (var f : b.path("attachments")) {
      var file = file(account, f);
      if ((size += file.data().length * 137L / 100) > settings.maxMessage()) throw new Problem(413, "TOO_BIG", "Les pièces jointes dépassent " + settings.maxMessage() / 1_048_576 + " Mo.");
      c.file(file);
    }
    var last = parent;
    Long answered = last == null ? null : db.one("SELECT m.id FROM messages m JOIN contents c ON c.id = m.content WHERE m.account = ? AND c.message_id = ? LIMIT 1", x -> x.getLong(1), account, last);
    return new Letter(c.build(), from, recipients, draft, answered);
  }
  /** Un fichier tout juste envoyé, ou repris d'un message (brouillon rouvert, transfert). */
  private Composer.File file(long account, JsonNode f) {
    if (f.path("upload").isTextual()) {
      UUID id;
      try { id = UUID.fromString(f.path("upload").asText()); } catch (IllegalArgumentException e) { throw Problem.bad("Pièce jointe inconnue."); }
      var file = db.one("SELECT * FROM uploads WHERE account = ? AND id = ?", x -> new Composer.File(x.getString("name"), x.getString("type"), x.getBytes("data")), account, id);
      if (file == null) throw Problem.bad("Une pièce jointe a expiré. Ajoutez-la à nouveau.");
      return file;
    }
    var root = Part.parse(raw(account, f.path("message").asLong()));
    var p = f.path("part").asText().equals("0") ? root : root.find(f.path("part").asText());
    if (p == null) throw Problem.bad("Pièce jointe inconnue.");
    return new Composer.File(p.filename() != null ? p.filename() : p.is("message/rfc822") ? "message.eml" : "piece-jointe", p.major + "/" + p.minor, p.content());
  }

  private Object draft(Request r) throws IOException {
    var letter = letter(r, false);
    long account = r.who.id();
    long id = mailbox.change(account, (tx, v) -> {
      if (letter.draft != null && tx.one("SELECT 1 FROM messages m JOIN folders f ON f.id = m.folder WHERE m.id = ? AND m.account = ? AND f.role = 'drafts'", x -> 1, letter.draft, account) == null) throw new Problem(409, "SENT", "Ce brouillon a déjà été envoyé ou supprimé.");
      long content = Mailbox.store(tx, letter.raw, null);
      var placed = Mailbox.place(tx, v, account, Mailbox.byRole(tx, account, "drafts").id(), content, List.of(Mailbox.DRAFT, Mailbox.SEEN), Instant.now());
      if (letter.draft != null) Mailbox.delete(tx, v, account, List.of(letter.draft));
      return placed.id();
    });
    return messages(account, "m.id = ?", id).getFirst();
  }
  private Object send(Request r) throws IOException {
    var letter = letter(r, true);
    return Map.of("id", post.send(r.who.id(), letter.sender, letter.recipients, letter.raw, letter.draft, letter.answered, settings.undoSeconds()), "undoSeconds", settings.undoSeconds());
  }

  /** Les gens à qui l'on écrit, ceux d'ici, puis ceux qui écrivent. */
  private Object contacts(Request r) {
    var q = r.query("q") == null ? "" : r.query("q").strip();
    if (q.length() < 2) return List.of();
    return db.list("""
        SELECT DISTINCT ON (rank, uses, address) address, name FROM (
          SELECT address, name, 1 AS rank, -uses AS uses FROM contacts WHERE account = ? AND uses > 0
          UNION ALL SELECT email, name, 2, 0 FROM accounts WHERE id <> ? AND split_part(email, '@', 2) = split_part(?, '@', 2)) a
        WHERE position(unaccent(lower(?)) IN unaccent(lower(coalesce(name, '') || ' ' || address))) > 0 ORDER BY rank, uses, address LIMIT 12""", x -> address(new Address(x.getString("name"), x.getString("address"), "")), r.who.id(), r.who.id(), r.who.email(), q)
        .stream().collect(java.util.stream.Collectors.toMap(m -> m.get("email"), m -> m, (a, b) -> a, LinkedHashMap::new)).values().stream().limit(8).toList();
  }
}
