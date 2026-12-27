package fr.pli.web;

import com.fasterxml.jackson.databind.JsonNode;
import fr.pli.Db;
import fr.pli.Settings;
import fr.pli.mail.Accounts;
import fr.pli.mail.Problem;
import fr.pli.mime.Address;
import fr.pli.trust.Dns;
import fr.pli.web.WebServer.Request;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Les réglages de chacun, et l'administration. */
final class SettingsApi {
  private final Settings settings;
  private final Db db;
  private final Accounts accounts;
  private final Dns dns;
  private final Clock clock;
  SettingsApi(Settings settings, Db db, Accounts accounts, Dns dns, Clock clock) { this.settings = settings; this.db = db; this.accounts = accounts; this.dns = dns; this.clock = clock; }

  void add(WebServer w) {
    w.route("GET", "settings", false, this::read);
    w.route("PUT", "settings", false, this::write);
    w.route("PUT", "settings/password", false, r -> {
      if (accounts.attempts.blocked(r.ip)) throw new Problem(429, "SLOW", "Trop d'essais. Réessayez dans quelques minutes.");
      if (!accounts.verify(r.who.id(), r.text("current"))) { accounts.attempts.failed(r.ip); throw Problem.bad("Le mot de passe actuel n'est pas le bon."); }
      accounts.setPassword(r.who.id(), r.text("password"), Accounts.fingerprint(r.token));
      return WebServer.NOTHING;
    });
    w.route("GET", "app-passwords", false, r -> db.list("SELECT * FROM app_passwords WHERE account = ? ORDER BY id", x -> map("id", x.getLong("id"), "name", x.getString("name"), "created", millis(Db.instant(x, "created")), "used", millis(Db.instant(x, "used"))), r.who.id()));
    w.route("POST", "app-passwords", false, r -> Map.of("password", accounts.addAppPassword(r.who.id(), r.text("name"))));
    w.route("DELETE", "app-passwords/*", false, r -> done(db.run("DELETE FROM app_passwords WHERE account = ? AND id = ?", r.who.id(), r.id(1))));
    w.route("GET", "rules", false, r -> db.list("SELECT * FROM rules WHERE account = ? ORDER BY id", x -> map("id", x.getLong("id"), "field", x.getString("field"), "contains", x.getString("contains"), "folder", x.getObject("folder"), "read", x.getBoolean("read"), "star", x.getBoolean("star")), r.who.id()));
    w.route("POST", "rules", false, this::addRule);
    w.route("DELETE", "rules/*", false, r -> done(db.run("DELETE FROM rules WHERE account = ? AND id = ?", r.who.id(), r.id(1))));

    w.admin("GET", "admin/domains", r -> db.list("SELECT d.name, (SELECT count(*) FROM accounts WHERE split_part(email, '@', 2) = d.name) AS accounts FROM domains d ORDER BY 1", x -> map("name", x.getString(1), "accounts", x.getLong(2))));
    w.admin("POST", "admin/domains", r -> { accounts.addDomain(r.text("name")); return WebServer.NOTHING; });
    w.admin("DELETE", "admin/domains/*", r -> {
      if (db.one("SELECT 1 FROM accounts WHERE split_part(email, '@', 2) = ? UNION SELECT 1 FROM aliases WHERE split_part(address, '@', 2) = ?", x -> 1, r.path.get(2), r.path.get(2)) != null) throw new Problem(409, "USED", "Des comptes ou des adresses utilisent encore ce domaine.");
      return done(db.run("DELETE FROM domains WHERE name = ?", r.path.get(2)));
    });
    w.admin("GET", "admin/domains/*/dns", this::records);
    w.admin("GET", "admin/accounts", r -> db.list("""
        SELECT a.id, a.email, a.name, a.admin, (SELECT coalesce(sum(length(c.raw)), 0) FROM messages m JOIN contents c ON c.id = m.content WHERE m.account = a.id) AS size,
          (SELECT count(*) FROM messages WHERE account = a.id) AS messages FROM accounts a ORDER BY a.email""", x -> map("id", x.getLong(1), "email", x.getString(2), "name", x.getString(3), "admin", x.getBoolean(4), "size", x.getLong(5), "messages", x.getLong(6))));
    w.admin("POST", "admin/accounts", r -> Map.of("id", accounts.create(r.text("email"), r.text("name"), r.text("password"), r.body().path("admin").asBoolean())));
    w.admin("PUT", "admin/accounts/*/password", r -> { if (accounts.account(r.id(2)) == null) throw Problem.missing("Ce compte n'existe pas."); accounts.setPassword(r.id(2), r.text("password"), new byte[0]); return WebServer.NOTHING; });
    w.admin("DELETE", "admin/accounts/*", r -> { if (r.id(2) == r.who.id()) throw new Problem(409, "SELF", "Vous ne pouvez pas supprimer votre propre compte."); accounts.delete(r.id(2)); return WebServer.NOTHING; });
    w.admin("GET", "admin/aliases", r -> db.list("SELECT l.address, l.account, a.email FROM aliases l JOIN accounts a ON a.id = l.account ORDER BY 1, 3", x -> map("address", x.getString(1), "account", x.getLong(2), "email", x.getString(3))));
    w.admin("POST", "admin/aliases", this::addAlias);
    w.admin("DELETE", "admin/aliases/*/*", r -> done(db.run("DELETE FROM aliases WHERE address = ? AND account = ?", java.net.URLDecoder.decode(r.path.get(2), java.nio.charset.StandardCharsets.UTF_8), r.id(3))));
    w.admin("GET", "admin/queue", r -> db.list("SELECT * FROM outbox WHERE attempts > 0 OR next < now() ORDER BY created LIMIT 200", x -> map("id", x.getLong("id"), "sender", x.getString("sender"), "recipient", x.getString("recipient"), "created", millis(Db.instant(x, "created")), "next", millis(Db.instant(x, "next")), "attempts", x.getInt("attempts"), "error", x.getString("error"))));
    w.admin("POST", "admin/queue/*/retry", r -> { var n = db.run("UPDATE outbox SET next = ? WHERE id = ? AND error IS NOT NULL", clock.instant(), r.id(2)); db.one("SELECT pg_notify('pli', 'outbox')", x -> null); return done(n); });
    w.admin("DELETE", "admin/queue/*", r -> done(db.run("DELETE FROM outbox WHERE id = ?", r.id(2))));
  }
  private static Object done(int n) { if (n == 0) throw Problem.missing("C'est déjà supprimé."); return WebServer.NOTHING; }
  private static Map<String, Object> map(Object... pairs) { var m = new LinkedHashMap<String, Object>(); for (int i = 0; i < pairs.length; i += 2) m.put((String) pairs[i], pairs[i + 1]); return m; }
  private static Long millis(Instant t) { return t == null ? null : t.toEpochMilli(); }

  private Object read(Request r) {
    var addresses = new ArrayList<>(List.of(r.who.email()));
    addresses.addAll(db.list("SELECT address FROM aliases WHERE account = ? AND address NOT LIKE '@%' ORDER BY 1", x -> x.getString(1), r.who.id()));
    return db.one("SELECT * FROM accounts WHERE id = ?", x -> map("name", x.getString("name"), "signature", x.getString("signature"), "awayUntil", millis(Db.instant(x, "away_until")), "awaySubject", x.getString("away_subject"), "awayText", x.getString("away_text"), "addresses", addresses, "host", settings.host(),
        "ports", Map.of("imap", settings.imapPort(), "imaps", settings.imapsPort(), "submission", settings.submissionPort(), "submissions", settings.submissionsPort())), r.who.id());
  }
  private Object write(Request r) throws IOException {
    var b = r.body();
    var name = r.text("name").strip();
    if (name.isEmpty() || name.length() > 100) throw Problem.bad("Il faut un nom, de 100 caractères au plus.");
    Instant until = b.path("awayUntil").isIntegralNumber() ? Instant.ofEpochMilli(b.path("awayUntil").asLong()) : null;
    if (until != null && r.text("awayText").isBlank()) throw Problem.bad("Écrivez la réponse à envoyer pendant votre absence.");
    if (r.text("signature").length() > 2000 || r.text("awayText").length() > 5000 || r.text("awaySubject").length() > 200) throw Problem.bad("Ce texte est trop long.");
    db.tx(tx -> {
      // Une nouvelle absence : chacun peut recevoir une réponse à nouveau.
      if (until != null && tx.one("SELECT 1 FROM accounts WHERE id = ? AND away_until > ?", x -> 1, r.who.id(), clock.instant()) == null) tx.run("DELETE FROM away_replies WHERE account = ?", r.who.id());
      return tx.run("UPDATE accounts SET name = ?, signature = ?, away_until = ?, away_subject = ?, away_text = ? WHERE id = ?", name, b.path("signature").asText(""), until, b.path("awaySubject").asText("").strip(), b.path("awayText").asText(""), r.who.id());
    });
    return WebServer.NOTHING;
  }
  private Object addRule(Request r) throws IOException {
    JsonNode b = r.body();
    var text = r.text("contains").strip();
    if (!Set.of("from", "to", "subject").contains(r.text("field")) || text.isEmpty() || text.length() > 200) throw Problem.bad("Il faut dire quoi chercher.");
    Long folder = b.path("folder").isIntegralNumber() ? b.path("folder").asLong() : null;
    if (folder != null && db.one("SELECT 1 FROM folders WHERE account = ? AND id = ? AND (role IS NULL OR role NOT IN ('drafts', 'sent'))", x -> 1, r.who.id(), folder) == null) throw Problem.missing("Ce dossier ne convient pas.");
    if (folder == null && !b.path("read").asBoolean() && !b.path("star").asBoolean()) throw Problem.bad("Il faut dire quoi faire du message.");
    if (db.one("SELECT count(*) FROM rules WHERE account = ?", x -> x.getLong(1), r.who.id()) >= 200) throw Problem.bad("200 règles au plus.");
    db.run("INSERT INTO rules (account, field, contains, folder, read, star) VALUES (?, ?, ?, ?, ?, ?)", r.who.id(), r.text("field"), text, folder, b.path("read").asBoolean(), b.path("star").asBoolean());
    return WebServer.NOTHING;
  }
  private Object addAlias(Request r) throws IOException {
    var a = Accounts.normal(r.text("address"));
    if (!Address.valid(a.startsWith("@") ? "x" + a : a) || a.contains("+")) throw Problem.bad("Cette adresse ne convient pas.");
    if (!accounts.local(a.substring(a.lastIndexOf('@') + 1))) throw Problem.bad("Ce domaine n'est pas ici.");
    long account = r.body().path("account").asLong();
    if (accounts.account(account) == null) throw Problem.missing("Ce compte n'existe pas.");
    db.tx(tx -> {
      tx.run("LOCK TABLE accounts IN SHARE ROW EXCLUSIVE MODE");
      if (tx.one("SELECT 1 FROM accounts WHERE email = ?", x -> 1, a) != null) throw new Problem(409, "EXISTS", "C'est déjà l'adresse d'un compte.");
      return tx.run("INSERT INTO aliases VALUES (?, ?) ON CONFLICT DO NOTHING", a, account);
    });
    return WebServer.NOTHING;
  }

  /** Ce qu'il faut publier dans le DNS pour ce domaine, et ce qui y est vraiment. */
  private Object records(Request r) {
    var name = r.path.get(2);
    var d = db.one("SELECT selector, private_key FROM domains WHERE name = ?", x -> new String[] {x.getString(1), x.getString(2)}, name);
    if (d == null) throw Problem.missing("Ce domaine n'est pas ici.");
    var out = new ArrayList<Object>();
    var key = publicKey(d[1]);
    out.add(record("MX", name, "10 " + settings.host() + ".", "Dit aux autres serveurs où déposer le courrier.", () -> dns.mx(name).stream().map(m -> m.preference() + " " + m.host() + ".").toList(), v -> v.toLowerCase().endsWith(" " + settings.host().toLowerCase() + ".")));
    out.add(record("TXT", name, "v=spf1 mx -all", "Dit quels serveurs ont le droit d'écrire pour ce domaine (SPF).", () -> dns.txt(name).stream().filter(t -> t.toLowerCase().startsWith("v=spf1")).toList(), v -> v.matches("(?i)v=spf1 .*\\S.*")));
    out.add(record("TXT", d[0] + "._domainkey." + name, "v=DKIM1; k=rsa; p=" + key, "La clé qui vérifie la signature de chaque message (DKIM).", () -> dns.txt(d[0] + "._domainkey." + name), v -> v.replaceAll("\\s", "").contains("p=" + key)));
    out.add(record("TXT", "_dmarc." + name, "v=DMARC1; p=quarantine", "Demande aux autres de se méfier des messages non signés (DMARC).", () -> dns.txt("_dmarc." + name), v -> v.matches("(?i)v\\s*=\\s*DMARC1.*")));
    return out;
  }
  private interface Ask { List<String> run() throws Dns.Unavailable; }
  private static Object record(String type, String name, String value, String why, Ask ask, java.util.function.Predicate<String> good) {
    try {
      var found = ask.run();
      return map("type", type, "name", name, "value", value, "why", why, "found", found, "state", found.stream().anyMatch(good) ? "ok" : found.isEmpty() ? "missing" : "different");
    } catch (Dns.Unavailable e) {
      return map("type", type, "name", name, "value", value, "why", why, "found", List.of(), "state", "unknown");
    }
  }
  private static String publicKey(String privateKey) {
    try {
      var f = KeyFactory.getInstance("RSA");
      var k = (RSAPrivateCrtKey) f.generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(privateKey)));
      return Base64.getEncoder().encodeToString(f.generatePublic(new RSAPublicKeySpec(k.getModulus(), k.getPublicExponent())).getEncoded());
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }
}
