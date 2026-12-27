package fr.pli.smtp;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Remet un message à un autre serveur. */
public final class SmtpClient {
  /** code 250 : pris en charge. 4xx : plus tard. 5xx : jamais. */
  public record Answer(int code, String text) {
    public boolean ok() { return code / 100 == 2; }
    public boolean never() { return code / 100 == 5; }
  }
  public record Login(String user, String password) {}

  private final Wire wire;
  private SmtpClient(Wire wire) { this.wire = wire; }

  /** Une réponse par destinataire. login : passer par un relais, donc en TLS vérifié. */
  public static Map<String, Answer> send(InetAddress ip, int port, String host, String myName, Login login, String sender, List<String> recipients, byte[] raw) throws IOException {
    var socket = new Socket();
    // Un serveur qui répond un octet par minute ne doit pas retenir un message pour toujours.
    var deadline = Thread.ofVirtual().start(() -> { try { Thread.sleep(600_000); socket.close(); } catch (InterruptedException | IOException e) { /* fini à temps */ } });
    try (var wire = new Wire(connect(socket, ip, port))) {
      return new SmtpClient(wire).run(host, myName, login, sender, recipients, raw);
    } finally {
      deadline.interrupt();
    }
  }
  private static Socket connect(Socket s, InetAddress ip, int port) throws IOException { s.connect(new InetSocketAddress(ip, port), 30_000); s.setSoTimeout(120_000); return s; }

  private Map<String, Answer> run(String host, String myName, Login login, String sender, List<String> recipients, byte[] raw) throws IOException {
    var out = new LinkedHashMap<String, Answer>();
    var hello = read();
    if (!hello.ok()) return all(recipients, hello);
    hello = ask("EHLO " + myName);
    if (!hello.ok()) hello = ask("HELO " + myName);
    if (!hello.ok()) return all(recipients, hello);
    if (offers(hello, "STARTTLS") && ask("STARTTLS").code == 220) { wire.nothingPending(); wire.upgrade(Tls.client(wire.socket(), host, login != null)); hello = ask("EHLO " + myName); }
    else if (login != null) throw new IOException("le relais ne propose pas TLS");
    if (login != null) {
      var a = ask("AUTH PLAIN " + Base64.getEncoder().encodeToString(("\0" + login.user + "\0" + login.password).getBytes(StandardCharsets.UTF_8)));
      if (!a.ok()) return all(recipients, new Answer(454, "le relais refuse l'identification : " + a.text));
    }
    boolean wide = !(sender + recipients).chars().allMatch(c -> c < 128);
    if (wide && !offers(hello, "SMTPUTF8")) return all(recipients, new Answer(553, "ce serveur ne connaît pas les adresses accentuées"));
    if (offers(hello, "SIZE")) {
      var m = java.util.regex.Pattern.compile("(?m)^SIZE (\\d{1,15})").matcher(hello.text);
      if (m.find() && Long.parseLong(m.group(1)) > 0 && raw.length > Long.parseLong(m.group(1))) return all(recipients, new Answer(552, "message trop gros pour ce serveur"));
    }
    var from = ask("MAIL FROM:<" + sender + ">" + (offers(hello, "8BITMIME") ? " BODY=8BITMIME" : "") + (wide ? " SMTPUTF8" : ""));
    if (!from.ok()) return all(recipients, from);
    boolean any = false;
    for (var r : recipients) { var a = ask("RCPT TO:<" + r + ">"); out.put(r, a); any |= a.ok(); }
    if (!any) { quit(); return out; }
    var go = ask("DATA");
    if (go.code == 354) {
      int at = 0;
      for (int i = 0; i < raw.length; i++) if (raw[i] == '.' && (i == 0 || raw[i - 1] == '\n')) { wire.write(raw, at, i - at).write("."); at = i; }
      wire.write(raw, at, raw.length - at);
      if (raw.length < 2 || raw[raw.length - 1] != '\n') wire.write("\r\n");
      wire.say(".");
      wire.socket().setSoTimeout(300_000);
      go = read();
    }
    var last = go;
    out.replaceAll((r, a) -> a.ok() ? last : a);
    quit();
    return out;
  }
  private static Map<String, Answer> all(List<String> recipients, Answer a) { var out = new LinkedHashMap<String, Answer>(); for (var r : recipients) out.put(r, a); return out; }
  private static boolean offers(Answer hello, String what) { return hello.text.lines().skip(1).anyMatch(l -> l.equalsIgnoreCase(what) || l.regionMatches(true, 0, what + " ", 0, what.length() + 1)); }
  /** Le message est déjà accepté : une impolitesse à la sortie n'y change rien. */
  private void quit() { try { wire.say("QUIT"); } catch (IOException e) { /* tant pis */ } }

  private Answer ask(String line) throws IOException { wire.sayText(line); return read(); }
  private Answer read() throws IOException {
    var text = new StringBuilder();
    for (int i = 0; i < 100; i++) {
      var line = wire.line(4000);
      if (line == null) throw new IOException("connexion coupée");
      if (!line.matches("(?s)[2-5]\\d\\d(?:[ -].*)?")) throw new IOException("réponse incompréhensible");
      if (i > 0) text.append('\n');
      text.append(line.length() > 4 ? new String(line.substring(4).getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8) : "");
      if (line.length() < 4 || line.charAt(3) == ' ') return new Answer(Integer.parseInt(line.substring(0, 3)), text.toString());
    }
    throw new IOException("réponse sans fin");
  }
}
