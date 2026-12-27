package fr.pli.mime;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Ce qu'une personne voit d'un message. */
public final class Message {
  private static final Pattern ID = Pattern.compile("<([^<>\\s]{1,900})>");
  public final Part root;
  /** Le corps lisible. L'un ou l'autre peut manquer. */
  public String plain, html;
  /** Morceaux à télécharger, et images citées par le HTML. */
  public final List<Part> attachments = new ArrayList<>(), inline = new ArrayList<>();

  public Message(byte[] raw) {
    root = Part.parse(raw);
    walk(root, false);
    if (html != null) attachments.removeIf(p -> {
      boolean cited = p.major.equals("image") && p.contentId() != null && html.contains(p.contentId());
      if (cited) inline.add(p);
      return cited;
    });
  }

  private void walk(Part p, boolean alternative) {
    if (p.major.equals("multipart") && !p.children.isEmpty()) { for (var c : p.children) walk(c, alternative || p.minor.equals("alternative")); return; }
    if (p.major.equals("multipart")) { add(p.text(), false); return; }
    if (p.attachment()) { attachments.add(p); return; }
    if (p.minor.equals("html")) { if (html == null) html = p.text(); else if (!alternative) html += "<hr>" + p.text(); }
    else if (p.major.equals("text")) add(p.text(), alternative);
  }
  private void add(String text, boolean alternative) {
    if (plain == null) plain = text; else if (!alternative) plain += "\n" + text;
    // Un texte ajouté à côté du HTML (pied de liste de diffusion) ne doit pas disparaître.
    if (html != null && !alternative) html += "<hr><pre>" + Html.escape(text) + "</pre>";
  }

  public String subject() { return clean(Words.decode(root.headers.get("Subject"))); }
  public List<Address> addresses(String header) { return root.headers.all(header).stream().flatMap(h -> Address.list(h).stream()).toList(); }
  public Address from() { var l = addresses("From"); return l.isEmpty() ? new Address(null, "", "") : l.getFirst(); }
  public OffsetDateTime date() { return Dates.parse(root.headers.get("Date")); }
  public String id() { var ids = ids("Message-ID"); return ids.isEmpty() ? null : ids.getFirst(); }
  /** Les messages auxquels celui-ci fait suite, du plus ancien au plus récent. */
  public List<String> references() {
    var out = new ArrayList<>(ids("References"));
    for (var id : ids("In-Reply-To")) if (!out.contains(id)) out.add(id);
    return out.size() > 50 ? out.subList(out.size() - 50, out.size()) : out;
  }
  private List<String> ids(String header) { var v = root.headers.get(header); return v == null ? List.of() : ID.matcher(v).results().map(m -> m.group(1)).toList(); }

  /** Le texte pour l'écran, l'aperçu et la recherche. */
  public String readable() { var t = plain != null && !plain.isBlank() ? plain : html != null ? Html.text(html) : ""; return t.replace("\0", "").replace("\r\n", "\n"); }

  static String clean(String s) { return s == null ? "" : s.replaceAll("[\\p{Cntrl}\\u202a-\\u202e\\u2066-\\u2069]+", " ").strip(); }
}
