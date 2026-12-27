package fr.pli.smtp;

import fr.pli.Settings;
import fr.pli.mail.Accounts;
import fr.pli.mail.Post;
import fr.pli.mail.Problem;
import fr.pli.mime.Address;
import fr.pli.mime.Composer;
import fr.pli.mime.Dates;
import fr.pli.mime.Headers;
import fr.pli.mime.Message;
import fr.pli.trust.Dkim;
import fr.pli.trust.Dmarc;
import fr.pli.trust.Dns;
import fr.pli.trust.Spf;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.slf4j.LoggerFactory;

/**
 * Reçoit le courrier. Deux portes : celle des autres serveurs, qui n'accepte que pour les gens d'ici, et celle des
 * logiciels de courrier (submission), qui demande de s'identifier et laisse écrire partout.
 */
public final class SmtpServer {
  private static final Pattern PATH = Pattern.compile("(?i)(?:FROM|TO):\\s*<([^<>]*)>\\s*(.*)");
  private final Settings settings;
  private final Accounts accounts;
  private final Post post;
  private final Dns dns;
  private final Tls tls;
  private final Clock clock;

  public SmtpServer(Settings settings, Accounts accounts, Post post, Dns dns, Tls tls, Clock clock) { this.settings = settings; this.accounts = accounts; this.post = post; this.dns = dns; this.tls = tls; this.clock = clock; }

  /** encrypted : TLS dès le premier octet, sans STARTTLS. */
  public Listener open(int port, boolean submission, boolean encrypted) throws IOException {
    return new Listener(submission ? "smtp-envoi" : "smtp", port, "421 4.7.0 Trop de connexions", w -> { if (encrypted) w.upgrade(tls.server(w.socket())); new Session(w, submission).run(); });
  }

  private final class Session {
    private final Wire wire;
    private final boolean submission;
    private final InetAddress ip;
    private final String origin;
    private String helo, sender;
    private boolean extended;
    private Accounts.Account who;
    /** Qui reçoit : le compte, et l'adresse qui y a mené. À la porte d'envoi, seules les adresses comptent. */
    private final Map<Long, String> receivers = new LinkedHashMap<>();
    private final LinkedHashSet<String> recipients = new LinkedHashSet<>();
    private int errors;

    Session(Wire wire, boolean submission) { this.wire = wire; this.submission = submission; ip = wire.socket().getInetAddress(); origin = ip.getHostAddress(); }

    void run() throws IOException {
      wire.say("220 " + settings.host() + " ESMTP Pli");
      while (true) {
        String line;
        try { line = wire.line(2000); } catch (Wire.TooLong e) { wire.say("500 5.5.2 Ligne trop longue"); return; }
        if (line == null) return;
        int space = line.indexOf(' ');
        String verb = (space < 0 ? line : line.substring(0, space)).toUpperCase(Locale.ROOT), rest = space < 0 ? "" : line.substring(space + 1).strip();
        try {
          switch (verb) {
            case "EHLO", "HELO" -> hello(verb.equals("EHLO"), rest);
            case "STARTTLS" -> startTls();
            case "AUTH" -> auth(rest);
            case "MAIL" -> mail(rest);
            case "RCPT" -> recipient(rest);
            case "DATA" -> data();
            case "RSET" -> { reset(); wire.say("250 2.0.0 OK"); }
            case "NOOP" -> wire.say("250 2.0.0 OK");
            case "VRFY" -> wire.say("252 2.1.5 Essayez toujours");
            case "QUIT" -> { wire.say("221 2.0.0 Au revoir"); return; }
            default -> refuse("500 5.5.1 Commande inconnue");
          }
        } catch (Problem p) {
          refuse((p.status == 429 ? "450 4.7.0 " : p.code.equals("WRONG") ? "535 5.7.8 " : "550 5.7.1 ") + p.getMessage());
        }
        if (errors >= 10) { wire.say("421 4.7.0 Trop d'erreurs"); return; }
      }
    }
    private void refuse(String s) throws IOException { errors++; wire.sayText(s); }
    private void reset() { sender = null; receivers.clear(); recipients.clear(); }

    private void hello(boolean ehlo, String name) throws IOException {
      if (name.isEmpty()) { refuse("501 5.5.4 Il manque votre nom"); return; }
      reset();
      helo = name.replaceAll("[^\\x21-\\x7e]", "");
      if (helo.length() > 255) helo = helo.substring(0, 255);
      extended = ehlo;
      if (!ehlo) { wire.say("250 " + settings.host()); return; }
      wire.write("250-" + settings.host() + "\r\n250-PIPELINING\r\n250-SIZE " + settings.maxMessage() + "\r\n250-8BITMIME\r\n250-SMTPUTF8\r\n250-ENHANCEDSTATUSCODES\r\n");
      if (!wire.secure()) wire.write("250-STARTTLS\r\n");
      if (submission && private_()) wire.write("250-AUTH PLAIN LOGIN\r\n");
      wire.say("250 HELP");
    }
    /** Un mot de passe ne circule en clair que sur la machine elle-même. */
    private boolean private_() { return wire.secure() || ip.isLoopbackAddress(); }

    private void startTls() throws IOException {
      if (wire.secure()) { refuse("503 5.5.1 Déjà chiffré"); return; }
      wire.nothingPending();
      wire.say("220 2.0.0 Allez-y");
      wire.upgrade(tls.server(wire.socket()));
      helo = null;
      reset();
    }

    private void auth(String rest) throws IOException {
      if (!submission) { refuse("502 5.5.1 Utilisez le port d'envoi"); return; }
      if (!private_()) { refuse("538 5.7.11 Passez d'abord en TLS (STARTTLS)"); return; }
      if (who != null || sender != null) { refuse("503 5.5.1 Pas maintenant"); return; }
      var parts = rest.split("\\s+", 2);
      String user, password;
      switch (parts[0].toUpperCase(Locale.ROOT)) {
        case "PLAIN" -> {
          var p = answer(parts.length > 1 ? parts[1] : null, "").split("\0", -1);
          if (p.length != 3) { refuse("501 5.5.2 Réponse illisible"); return; }
          user = p[1];
          password = p[2];
        }
        case "LOGIN" -> { user = answer(parts.length > 1 ? parts[1] : null, "VXNlcm5hbWU6"); password = answer(null, "UGFzc3dvcmQ6"); }
        default -> { refuse("504 5.5.4 Méthode inconnue"); return; }
      }
      who = accounts.signInApp(user, password, origin);
      wire.say("235 2.7.0 Bienvenue");
    }
    private String answer(String given, String prompt) throws IOException {
      if (given == null) { wire.say("334 " + prompt); given = wire.line(2000); if (given == null) throw new IOException("parti"); }
      try { return new String(Base64.getDecoder().decode(given.equals("=") ? "" : given), StandardCharsets.UTF_8); } catch (IllegalArgumentException e) { return ""; }
    }

    private void mail(String rest) throws IOException {
      if (helo == null) { refuse("503 5.5.1 Dites d'abord bonjour (EHLO)"); return; }
      if (submission && who == null) { refuse("530 5.7.0 Identifiez-vous d'abord"); return; }
      if (sender != null) { refuse("503 5.5.1 Un message est déjà commencé"); return; }
      var m = PATH.matcher(rest);
      if (!m.matches() || !rest.regionMatches(true, 0, "FROM:", 0, 5)) { refuse("501 5.5.4 MAIL FROM:<adresse>"); return; }
      var size = Pattern.compile("(?i)(?:^|\\s)SIZE=(\\d{1,15})").matcher(m.group(2));
      if (size.find() && Long.parseLong(size.group(1)) > settings.maxMessage()) { refuse("552 5.3.4 Message trop gros"); return; }
      var a = utf8(m.group(1));
      if (!a.isEmpty() && !Address.valid(a)) { refuse("553 5.1.7 Adresse d'expéditeur non valide"); return; }
      if (submission && !accounts.owns(who.id(), a)) { refuse("553 5.7.1 Cette adresse n'est pas la vôtre"); return; }
      sender = a;
      wire.say("250 2.1.0 OK");
    }
    private static String utf8(String latin) { return new String(latin.getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8); }

    private void recipient(String rest) throws IOException {
      if (sender == null) { refuse("503 5.5.1 Il manque MAIL FROM"); return; }
      var m = PATH.matcher(rest);
      var a = m.matches() ? utf8(m.group(1)) : "";
      if (a.equalsIgnoreCase("postmaster")) a = "postmaster@" + settings.host();
      if (!Address.valid(a)) { refuse("501 5.1.3 Adresse non valide"); return; }
      if (recipients.size() >= 100) { wire.sayText("452 4.5.3 Trop de destinataires"); return; }
      if (submission) post.checkRecipient(a);
      else {
        var found = accounts.receivers(a);
        if (found.isEmpty()) { refuse(accounts.local(a.substring(a.lastIndexOf('@') + 1)) ? "550 5.1.1 Personne n'a cette adresse" : "550 5.7.1 Ce serveur ne transmet pas pour ce domaine"); return; }
        for (var id : found) receivers.putIfAbsent(id, a);
      }
      recipients.add(a);
      wire.say("250 2.1.5 OK");
    }

    private void data() throws IOException {
      if (recipients.isEmpty()) { refuse("503 5.5.1 Il manque un destinataire"); return; }
      wire.say("354 Terminez par un point seul sur une ligne");
      wire.socket().setSoTimeout(180_000);
      var data = wire.data(settings.maxMessage());
      wire.socket().setSoTimeout(60_000);
      String answer;
      if (data.tooBig()) answer = "552 5.3.4 Message trop gros";
      else if (data.badLines()) answer = "550 5.6.0 Fins de ligne incorrectes";
      else try {
        answer = submission ? submit(data.bytes()) : receive(data.bytes());
      } catch (Problem p) {
        answer = (p.status == 429 ? "450 4.7.0 " : "550 5.7.1 ") + p.getMessage();
      } catch (RuntimeException e) {
        // Rien n'est rangé : l'autre serveur gardera le message et recommencera.
        LoggerFactory.getLogger(SmtpServer.class).error("Message non rangé", e);
        answer = "451 4.3.0 Problème passager, réessayez";
      }
      reset();
      if (answer.startsWith("2")) wire.sayText(answer); else refuse(answer);
    }
    private String received(String id) {
      // L'adresse IP d'une personne d'ici ne regarde pas ses correspondants.
      var from = submission ? "" : "from " + helo + " ([" + origin + "])\r\n ";
      return "Received: " + from + "by " + settings.host() + " with " + (extended ? "ESMTP" : "SMTP") + (extended && wire.secure() ? "S" : "") + (submission ? "A" : "") + " id " + id + ";\r\n " + Dates.header(clock.instant()) + "\r\n";
    }
    private String submit(byte[] raw) {
      var id = Composer.token();
      post.submit(who.id(), sender, recipients, concat(received(id).getBytes(StandardCharsets.US_ASCII), raw));
      return "250 2.0.0 Pris en charge " + id;
    }

    private String receive(byte[] raw) {
      var h = new Headers(raw, 0, raw.length);
      if (h.all("Received").size() > 50) return "554 5.4.6 Ce message tourne en rond";
      var from = new Message(raw).addresses("From");
      if (h.all("From").size() != 1 || from.isEmpty() || from.stream().map(a -> a.host().toLowerCase(Locale.ROOT)).distinct().count() != 1) return "550 5.7.1 Il faut un expéditeur (From), et un seul domaine";
      var domain = from.getFirst().host().toLowerCase(Locale.ROOT);
      var spf = Spf.check(dns, ip, sender, helo);
      var spfDomain = sender.isEmpty() ? helo : sender.substring(sender.lastIndexOf('@') + 1);
      var dkim = Dkim.verify(raw, dns, clock.instant());
      Dmarc.Verdict verdict;
      try { verdict = Dmarc.check(dns, domain, spf, spfDomain, dkim); } catch (Dns.Unavailable e) { verdict = new Dmarc.Verdict(false, false, Dmarc.Policy.NONE); }
      if (verdict.published() && !verdict.pass() && verdict.policy() == Dmarc.Policy.REJECT) return "550 5.7.26 " + domain + " demande de refuser les messages non authentifiés (DMARC)";
      var dmarc = !verdict.published() ? "none" : verdict.pass() ? "pass" : "fail";
      var results = new StringBuilder("Authentication-Results: " + settings.host() + ";\r\n spf=" + spf.name().toLowerCase(Locale.ROOT) + " smtp.mailfrom=" + ascii(spfDomain));
      for (var c : dkim) results.append(";\r\n dkim=").append(c.result().name().toLowerCase(Locale.ROOT)).append(" header.d=").append(ascii(c.domain())).append(" header.s=").append(ascii(c.selector()));
      results.append(";\r\n dmarc=").append(dmarc).append(" header.from=").append(ascii(domain)).append("\r\n");
      var id = Composer.token();
      var out = new ByteArrayOutputStream(raw.length + 1000);
      out.writeBytes(("Return-Path: <" + sender + ">\r\n" + received(id) + results).getBytes(StandardCharsets.UTF_8));
      // Quelqu'un pourrait avoir écrit d'avance des résultats à notre nom.
      int at = 0;
      for (var f : h.fields) if (f.name().equalsIgnoreCase("Return-Path") || f.name().equalsIgnoreCase("Authentication-Results") && h.latin(f).toLowerCase(Locale.ROOT).startsWith(settings.host().toLowerCase(Locale.ROOT))) { out.write(raw, at, f.start() - at); at = f.end(); }
      out.write(raw, at, raw.length - at);
      var signers = dkim.stream().filter(c -> c.result() == Dkim.Result.PASS).map(Dkim.Check::domain).distinct().toList();
      boolean suspect = verdict.published() && !verdict.pass() && verdict.policy() == Dmarc.Policy.QUARANTINE;
      post.deliver(out.toByteArray(), sender, receivers, new Post.Trust(spf.name().toLowerCase(Locale.ROOT), signers, dmarc, domain), suspect);
      return "250 2.0.0 Reçu " + id;
    }
    private static String ascii(String s) { return s.replaceAll("[^A-Za-z0-9._-]", "?"); }
  }
  static byte[] concat(byte[] a, byte[] b) { var out = java.util.Arrays.copyOf(a, a.length + b.length); System.arraycopy(b, 0, out, a.length, b.length); return out; }
}
