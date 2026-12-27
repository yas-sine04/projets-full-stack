package fr.pli;

import fr.pli.mail.Accounts;
import fr.pli.mail.Mailbox;
import fr.pli.mail.Post;
import fr.pli.mime.Address;
import fr.pli.mime.Composer;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/** Une petite association imaginaire, pour essayer. Mot de passe de tout le monde : demo-pli-2026. */
final class Demo {
  private static final String DOMAIN = "lesateliers.example", PASSWORD = "demo-pli-2026";
  private final Db db;
  private final Accounts accounts;
  private final Mailbox mailbox;
  private final Clock clock;
  Demo(Db db, Accounts accounts, Mailbox mailbox, Clock clock) { this.db = db; this.accounts = accounts; this.mailbox = mailbox; this.clock = clock; }

  void fill() {
    if (accounts.local(DOMAIN)) return;
    accounts.addDomain(DOMAIN);
    long nora = accounts.create("nora@" + DOMAIN, "Nora Lemaire", PASSWORD, true), sami = accounts.create("sami@" + DOMAIN, "Sami Benali", PASSWORD, false);
    db.run("INSERT INTO aliases VALUES (?, ?), (?, ?)", "contact@" + DOMAIN, nora, "contact@" + DOMAIN, sami);
    db.run("UPDATE accounts SET signature = 'Nora Lemaire\nLes Ateliers du quai' WHERE id = ?", nora);
    long invoices = mailbox.createFolder(nora, "Factures"), stands = mailbox.createFolder(nora, "Fête de printemps");
    db.run("INSERT INTO rules (account, field, contains, folder) VALUES (?, 'subject', 'facture', ?)", nora, invoices);
    db.run("INSERT INTO app_passwords (account, name, hash) VALUES (?, 'Démonstration', sha256('demodemodemodemodemo'::bytea))", nora);

    put(nora, 50, "Mairie de Port-Louvel", "culture@port-louvel.example", "Fête de printemps : votre dossier est accepté", "stand-1", null, "pass", "Bonjour,\n\nVotre demande pour la fête de printemps est acceptée. Vous disposez de l'emplacement B12, sur le quai, de 9 h à 19 h.\n\nMerci de nous dire avant vendredi si vous avez besoin d'une arrivée électrique.\n\nCordialement,\nLe service culturel", stands, true);
    own(nora, 49, "culture@port-louvel.example", "Re: Fête de printemps : votre dossier est accepté", "stand-2", "stand-1", "Bonjour,\n\nMerci, c'est une très bonne nouvelle. Oui, il nous faut une prise pour le tour de potier (2 000 W).\n\nBonne journée,\nNora Lemaire");
    put(nora, 26, "Mairie de Port-Louvel", "culture@port-louvel.example", "Re: Fête de printemps : votre dossier est accepté", "stand-3", "stand-2", "pass", "C'est noté pour la prise. Le montage se fait la veille à partir de 14 h.\n\n> Oui, il nous faut une prise pour le tour de potier (2 000 W).\n", null, false);
    put(nora, 30, "Papeterie Vasseur", "facturation@papeterie-vasseur.example", "Facture 2026-0418", "facture-1", null, "pass", "Bonjour,\n\nVous trouverez ci-joint la facture de votre commande de papier aquarelle, à régler sous 30 jours.\n\nPapeterie Vasseur", null, false, new Composer.File("facture-2026-0418.pdf", "application/pdf", pdf()));
    put(nora, 22, "Sami Benali", "sami@" + DOMAIN, "Planning des ateliers de mai", "mai-1", null, "pass", "Salut Nora,\n\nVoici ce que je propose pour mai :\n\n- mardi 5 : gravure, 8 places\n- mardi 12 : reliure, 6 places\n- mardi 19 : céramique, 10 places\n\nTu peux relire avant que je publie ?\n\nSami", null, true);
    own(nora, 21, "sami@" + DOMAIN, "Re: Planning des ateliers de mai", "mai-2", "mai-1", "Parfait pour moi. On peut passer la céramique à 8 places ? Le four est petit.\n\nNora");
    put(nora, 20, "Sami Benali", "sami@" + DOMAIN, "Re: Planning des ateliers de mai", "mai-3", "mai-2", "pass", "Oui, 8 places. Je publie ce soir.\n\nSami", null, false);
    html(nora, 9);
    put(nora, 6, "Votre banque", "securite@banque-du-quai.example", "Action requise : confirmez vos coordonnées", "banque-1", null, "fail", "Cher client,\n\nVotre accès sera suspendu dans 24 heures. Confirmez vos coordonnées sur http://banque-du-quai.verification.example/\n", mailbox.folders(nora).stream().filter(f -> "junk".equals(f.role())).findFirst().orElseThrow().id(), false);
    put(nora, 3, "Élodie Marchand", "elodie.marchand@courriel.example", "Inscription à l'atelier de reliure", "elodie-1", null, "none", "Bonjour,\n\nJ'aimerais m'inscrire à l'atelier de reliure du mardi 12 mai, avec ma fille de 14 ans. Reste-t-il deux places ?\n\nMerci d'avance,\nÉlodie Marchand", null, false);
    put(sami, 21, "Nora Lemaire", "nora@" + DOMAIN, "Re: Planning des ateliers de mai", "mai-2", "mai-1", "pass", "Parfait pour moi. On peut passer la céramique à 8 places ? Le four est petit.\n\nNora", null, true);
  }

  private void put(long account, int hoursAgo, String name, String from, String subject, String id, String parent, String dmarc, String text, Long folder, boolean read, Composer.File... files) {
    var to = accounts.account(account);
    var at = clock.instant().minus(Duration.ofHours(hoursAgo));
    var refs = parent == null ? List.<String>of() : List.of(parent + "@demo.example");
    var c = new Composer().date(at).addresses("From", Address.list("\"" + name + "\" <" + from + ">")).addresses("To", Address.list("\"" + to.name() + "\" <" + to.email() + ">")).subject(subject).header("Message-ID", "<" + id + "@demo.example>").ids("In-Reply-To", refs).ids("References", refs).text(text);
    for (var f : files) c.file(f);
    var domain = from.substring(from.indexOf('@') + 1);
    store(account, c.build(), new Post.Trust(domain.equals(DOMAIN) ? "interne" : dmarc.equals("fail") ? "fail" : "pass", dmarc.equals("pass") && !domain.equals(DOMAIN) ? List.of(domain) : List.of(), dmarc, domain), folder, files.length > 0 ? "Factures" : null, read, at);
  }
  private void store(long account, byte[] raw, Post.Trust trust, Long folder, String named, boolean read, java.time.Instant at) {
    var all = mailbox.folders(account);
    long target = folder != null ? folder : all.stream().filter(f -> named != null ? f.name().equals(named) : "inbox".equals(f.role())).findFirst().orElseThrow().id();
    var flags = new ArrayList<String>();
    if (read) flags.add(Mailbox.SEEN);
    try {
      var json = trust == null ? null : Post.JSON.writeValueAsString(trust);
      mailbox.change(account, (tx, v) -> Mailbox.place(tx, v, account, target, Mailbox.store(tx, raw, json), flags, at));
    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
      throw new IllegalStateException(e);
    }
  }
  private void own(long account, int hoursAgo, String to, String subject, String id, String parent, String text) {
    var me = accounts.account(account);
    var at = clock.instant().minus(Duration.ofHours(hoursAgo));
    var refs = List.of(parent + "@demo.example");
    store(account, new Composer().date(at).addresses("From", Address.list("\"" + me.name() + "\" <" + me.email() + ">")).header("To", to).subject(subject).header("Message-ID", "<" + id + "@demo.example>").ids("In-Reply-To", refs).ids("References", refs).text(text).build(), null, mailbox.folders(account).stream().filter(f -> "sent".equals(f.role())).findFirst().orElseThrow().id(), null, true, at);
  }
  private void html(long account, int hoursAgo) {
    var at = clock.instant().minus(Duration.ofHours(hoursAgo));
    var body = "<div style=\"background:#f3efe6;padding:24px\"><table align=\"center\" width=\"520\" style=\"background:#ffffff;max-width:100%\" cellpadding=\"24\"><tr><td><h1 style=\"color:#7a2e1d;margin:0 0 12px\">La lettre des métiers d'art</h1><img src=\"https://images.lettre-metiers.example/mai.jpg\" alt=\"Un atelier de vannerie\" width=\"470\"><p>En mai, trois expositions à ne pas manquer et un appel à projets ouvert <b>jusqu'au 30</b>.</p><p><a href=\"https://lettre-metiers.example/appel\" style=\"background:#7a2e1d;color:#ffffff;padding:10px 18px;text-decoration:none\">Lire l'appel à projets</a></p><p style=\"font-size:12px;color:#666666\">Vous recevez cette lettre car vous y êtes abonné·e.</p></td></tr></table></div><script>alert(1)</script>";
    var raw = "Date: " + fr.pli.mime.Dates.header(at) + "\r\nFrom: =?UTF-8?Q?La_lettre_des_m=C3=A9tiers_d'art?= <lettre@lettre-metiers.example>\r\nTo: nora@" + DOMAIN + "\r\nSubject: =?UTF-8?Q?Mai_:_trois_expositions,_un_appel_=C3=A0_projets?=\r\nMessage-ID: <lettre-1@demo.example>\r\nList-Unsubscribe: <https://lettre-metiers.example/fin>\r\nMIME-Version: 1.0\r\nContent-Type: text/html; charset=utf-8\r\nContent-Transfer-Encoding: base64\r\n\r\n" + Base64.getMimeEncoder().encodeToString(body.getBytes(StandardCharsets.UTF_8)) + "\r\n";
    store(account, raw.getBytes(StandardCharsets.UTF_8), new Post.Trust("pass", List.of("lettre-metiers.example"), "pass", "lettre-metiers.example"), null, null, false, at);
  }
  /** Une page blanche portant une ligne : le plus petit PDF utile. */
  private static byte[] pdf() {
    var parts = List.of("<</Type/Catalog/Pages 2 0 R>>", "<</Type/Pages/Kids[3 0 R]/Count 1>>", "<</Type/Page/Parent 2 0 R/MediaBox[0 0 420 595]/Contents 4 0 R/Resources<</Font<</F 5 0 R>>>>>>", "<</Length 58>>stream\nBT /F 16 Tf 40 520 Td (Facture 2026-0418 : 84,60 EUR) Tj ET \nendstream", "<</Type/Font/Subtype/Type1/BaseFont/Helvetica>>");
    var out = new StringBuilder("%PDF-1.4\n");
    var at = new ArrayList<Integer>();
    for (int i = 0; i < parts.size(); i++) { at.add(out.length()); out.append(i + 1).append(" 0 obj").append(parts.get(i)).append("endobj\n"); }
    int xref = out.length();
    out.append("xref\n0 6\n0000000000 65535 f \n");
    for (int a : at) out.append(String.format("%010d 00000 n \n", a));
    return out.append("trailer<</Size 6/Root 1 0 R>>\nstartxref\n").append(xref).append("\n%%EOF\n").toString().getBytes(StandardCharsets.US_ASCII);
  }
}
