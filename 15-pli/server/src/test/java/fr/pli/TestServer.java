package fr.pli;

import fr.pli.trust.Zone;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.CookieManager;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;

/** Le vrai serveur sur une base neuve, avec un DNS de papier, une horloge réglable et un serveur de courrier en face. */
final class TestServer implements AutoCloseable {
  static final String PASSWORD = "un-bon-mot-de-passe";
  /** L'horloge de la machine, plus un décalage. */
  static final class Shifted extends Clock {
    volatile Duration shift = Duration.ZERO;
    @Override public ZoneId getZone() { return ZoneOffset.UTC; }
    @Override public Clock withZone(ZoneId z) { return this; }
    @Override public Instant instant() { return Instant.now().plus(shift); }
    void forward(Duration d) { shift = shift.plus(d); }
  }
  final TestDatabase database = new TestDatabase();
  final Shifted clock = new Shifted();
  final Zone zone = new Zone();
  final Neighbour neighbour = new Neighbour();
  final App app;
  final long ada, bob;

  TestServer() throws Exception {
    app = start();
    app.accounts.addDomain("ici.example");
    ada = app.accounts.create("ada@ici.example", "Ada", PASSWORD, true);
    bob = app.accounts.create("bob@ici.example", "Bob", PASSWORD, false);
    zone.add("ailleurs.example", "MX", "10 mx.ailleurs.example").add("mx.ailleurs.example", "A", "127.0.0.1").add("ailleurs.example", "TXT", "v=spf1 ip4:127.0.0.1 -all").add("_dmarc.ailleurs.example", "TXT", "v=DMARC1; p=reject")
        .add("strict.example", "TXT", "v=spf1 -all").add("_dmarc.strict.example", "TXT", "v=DMARC1; p=reject").add("mefiant.example", "TXT", "v=spf1 -all").add("_dmarc.mefiant.example", "TXT", "v=DMARC1; p=quarantine");
  }
  /** Un serveur de plus sur la même base. */
  App start() throws Exception {
    var env = new HashMap<>(Map.of("DATABASE_URL", database.url(), "DATABASE_USER", database.user[0], "DATABASE_PASSWORD", database.user[1], "MAIL_HOST", "mx.ici.example", "ALLOW_PRIVATE_NETWORK", "true", "MAX_MESSAGE_MB", "2", "UNDO_SECONDS", "10"));
    for (var p : List.of("PORT", "SMTP_PORT", "SUBMISSION_PORT", "SUBMISSIONS_PORT", "IMAP_PORT", "IMAPS_PORT")) env.put(p, "0");
    return new App(Settings.from(env), clock, zone, neighbour.server.getLocalPort());
  }
  @Override public void close() { app.close(); neighbour.close(); database.close(); }

  static void until(Callable<Boolean> test) throws Exception {
    for (int i = 0; i < 400; i++) { if (test.call()) return; Thread.sleep(25); }
    throw new AssertionError("toujours pas au bout de dix secondes");
  }
  /** Les objets des messages d'un dossier, par son rôle ou son nom. */
  List<String> subjects(long account, String folder) { return app.db.list("SELECT c.subject FROM messages m JOIN folders f ON f.id = m.folder JOIN contents c ON c.id = m.content WHERE m.account = ? AND (f.role = ? OR f.name = ?) ORDER BY m.uid", r -> r.getString(1), account, folder, folder); }
  String raw(long account, String subject) { return app.db.one("SELECT c.raw FROM messages m JOIN contents c ON c.id = m.content WHERE m.account = ? AND c.subject = ?", r -> new String(r.getBytes(1), StandardCharsets.UTF_8), account, subject); }
  /** Un message venu d'ailleurs. */
  String arrive(String from, String to, String subject, String... headers) throws Exception {
    try (var s = new Talk(app.smtp.port())) {
      s.say("EHLO mx.ailleurs.example"); s.say("MAIL FROM:<" + from + ">"); var known = s.say("RCPT TO:<" + to + ">");
      if (!known.startsWith("250")) return known;
      s.say("DATA");
      return s.say("From: Quelqu'un <" + from + ">\r\nTo: " + to + "\r\nSubject: " + subject + "\r\nMessage-ID: <" + subject.replaceAll("\\W", "") + "@ailleurs.example>\r\n" + (headers.length == 0 ? "" : String.join("\r\n", headers) + "\r\n") + "\r\nBonjour\r\n.");
    }
  }

  /** Parle SMTP ou IMAP à la main. */
  static final class Talk implements AutoCloseable {
    final Socket socket;
    private BufferedReader in;
    Talk(int port) throws Exception { this(new Socket("127.0.0.1", port)); read(); }
    Talk(Socket s) throws Exception { socket = s; s.setSoTimeout(10_000); in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8)); }
    void send(String s) throws Exception { socket.getOutputStream().write(s.getBytes(StandardCharsets.UTF_8)); }
    String read() throws Exception { var l = in.readLine(); while (l != null && l.length() > 3 && l.charAt(3) == '-') l = in.readLine(); return l == null ? "(coupé)" : l; }
    String say(String s) throws Exception { send(s + "\r\n"); return read(); }
    /** Une commande IMAP : tout, jusqu'à la réponse finale. */
    List<String> imap(String command) throws Exception {
      send("t " + command + "\r\n");
      var out = new ArrayList<String>();
      do out.add(String.valueOf(in.readLine())); while (!out.getLast().startsWith("t ") && !out.getLast().equals("null") && !out.getLast().startsWith("+"));
      return out;
    }
    String line() throws Exception { return in.readLine(); }
    @Override public void close() throws Exception { socket.close(); }
  }

  /** Un serveur d'en face : « refus… » n'existe pas, « tard… » est occupé tant que busy est vrai. */
  static final class Neighbour implements AutoCloseable {
    record Got(String sender, List<String> recipients, String data) {}
    final ServerSocket server;
    final List<Got> got = new CopyOnWriteArrayList<>();
    volatile boolean busy = true;
    Neighbour() throws Exception {
      server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
      Thread.ofVirtual().start(() -> { while (!server.isClosed()) try { var s = server.accept(); Thread.ofVirtual().start(() -> { try (s) { serve(s); } catch (Exception e) { /* parti */ } }); } catch (Exception e) { return; } });
    }
    private void serve(Socket s) throws Exception {
      var t = new Talk(s);
      var sender = "";
      var to = new ArrayList<String>();
      t.send("220 en face\r\n");
      for (String l; (l = t.line()) != null; ) {
        var up = l.toUpperCase();
        if (up.startsWith("MAIL")) { sender = l.replaceAll(".*<(.*)>.*", "$1"); to.clear(); }
        if (up.startsWith("RCPT")) {
          var a = l.replaceAll(".*<(.*)>.*", "$1");
          if (a.startsWith("refus")) { t.send("550 5.1.1 Inconnu\r\n"); continue; }
          if (a.startsWith("tard") && busy) { t.send("451 4.2.1 Repassez\r\n"); continue; }
          to.add(a);
        }
        if (up.equals("DATA")) {
          t.send("354 go\r\n");
          var b = new StringBuilder();
          while (!(l = t.line()).equals(".")) b.append(l.startsWith(".") ? l.substring(1) : l).append("\r\n");
          got.add(new Got(sender, List.copyOf(to), b.toString()));
        }
        t.send("250 ok\r\n");
        if (up.equals("QUIT")) return;
      }
    }
    @Override public void close() { try { server.close(); } catch (Exception e) { /* fermé */ } }
  }

  /** Le webmail, vu d'un navigateur. */
  final class Browser {
    final HttpClient http = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();
    HttpResponse<String> call(String method, String path, String body, String... headers) throws Exception {
      var r = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + app.httpPort() + "/api/" + path)).method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
      if (headers.length > 0) r.headers(headers); else r.header("Content-Type", "application/json");
      return http.send(r.build(), HttpResponse.BodyHandlers.ofString());
    }
    com.fasterxml.jackson.databind.JsonNode json(String method, String path, String body) throws Exception {
      var r = call(method, path, body);
      if (r.statusCode() != 200) throw new AssertionError(method + " " + path + " : " + r.statusCode() + " " + r.body());
      return new com.fasterxml.jackson.databind.ObjectMapper().readTree(r.body());
    }
    long folder(String role) throws Exception { for (var f : json("GET", "folders", null)) if (f.path("role").asText().equals(role) || f.path("name").asText().equals(role)) return f.path("id").asLong(); throw new AssertionError(role); }
  }
  Browser signIn(String who) throws Exception { var b = new Browser(); b.json("POST", "session", "{\"email\":\"" + who + "@ici.example\",\"password\":\"" + PASSWORD + "\"}"); return b; }
}
