package fr.pli.mime;

import java.net.URI;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Comment;
import org.jsoup.nodes.DataNode;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;

/**
 * Nettoie le HTML d'un message : seul ce qui est dans les listes ci-dessous passe. C'est la première barrière ; la
 * seconde est le cadre isolé, sans script ni accès au réseau, où le résultat est affiché.
 */
public final class Html {
  private Html() {}
  private static final Set<String> TAGS = Set.of("a", "abbr", "address", "article", "b", "big", "blockquote", "br", "caption", "center", "cite", "code", "col", "colgroup", "dd", "del", "details", "div", "dl", "dt", "em", "figcaption", "figure", "font", "footer", "h1", "h2", "h3", "h4", "h5", "h6", "header", "hr", "i", "img", "ins", "kbd", "li", "main", "mark", "ol", "p", "pre", "q", "s", "section", "small", "span", "strike", "strong", "sub", "summary", "sup", "table", "tbody", "td", "tfoot", "th", "thead", "tr", "tt", "u", "ul");
  /** Retirés avec leur contenu ; les autres balises inconnues disparaissent mais laissent leur texte. */
  private static final Set<String> GONE = Set.of("script", "style", "head", "title", "iframe", "object", "embed", "svg", "math", "template", "noscript", "select", "textarea", "audio", "video", "canvas", "applet", "frameset", "xmp", "plaintext", "noembed", "noframes");
  private static final Set<String> ATTRIBUTES = Set.of("align", "alt", "bgcolor", "border", "cellpadding", "cellspacing", "color", "colspan", "dir", "face", "height", "hspace", "lang", "nowrap", "rowspan", "size", "span", "start", "title", "type", "valign", "vspace", "width");
  private static final Pattern STYLE = Pattern.compile("(?:background-color|border(?:-(?:top|right|bottom|left|collapse|spacing|radius|color|style|width))*|clear|color|direction|display|float|font(?:-(?:family|size|style|weight|variant))?|height|letter-spacing|line-height|list-style(?:-type)?|margin(?:-(?:top|right|bottom|left))?|max-(?:width|height)|min-(?:width|height)|padding(?:-(?:top|right|bottom|left))?|table-layout|text-(?:align|decoration|indent|transform)|vertical-align|white-space|width|word-(?:break|spacing|wrap)|background)");
  private static final Pattern VALUE = Pattern.compile("[\\w\\s#%.,()'\"!+-]*");

  public record Clean(String html, boolean remote) {}

  /** images : montrer aussi celles d'Internet, qui préviennent l'expéditeur que le message est lu. cid : adresse des images jointes. */
  public static Clean clean(String html, boolean images, Map<String, String> cid) {
    var body = Jsoup.parse(html).body();
    var remote = new boolean[1];
    clean(body, images, cid, remote);
    return new Clean(body.html(), remote[0]);
  }

  private static void clean(Element parent, boolean images, Map<String, String> cid, boolean[] remote) {
    // Une pile plutôt que la récursion : un message peut imbriquer cent mille balises.
    var todo = new java.util.ArrayDeque<Node>(parent.childNodes().reversed());
    while (!todo.isEmpty()) {
      var n = todo.poll();
      if (n instanceof TextNode) continue;
      if (n instanceof Comment || n instanceof DataNode || !(n instanceof Element e) || GONE.contains(name(n))) { n.remove(); continue; }
      var kids = java.util.List.copyOf(e.childNodes());
      if (!TAGS.contains(name(e))) e.unwrap(); else attributes(e, images, cid, remote);
      for (var k : kids.reversed()) todo.push(k);
    }
  }
  private static String name(Node n) { return n.nodeName().toLowerCase(Locale.ROOT); }

  private static void attributes(Element e, boolean images, Map<String, String> cid, boolean[] remote) {
    String href = e.attr("href"), src = e.attr("src"), style = e.attr("style");
    for (var a : e.attributes().asList()) if (!ATTRIBUTES.contains(a.getKey().toLowerCase(Locale.ROOT)) || a.getValue().length() > 500) e.removeAttr(a.getKey());
    var css = new StringBuilder();
    for (var rule : style.split(";")) {
      int colon = rule.indexOf(':');
      if (colon < 0) continue;
      String name = rule.substring(0, colon).strip().toLowerCase(Locale.ROOT), value = rule.substring(colon + 1).strip(), low = value.toLowerCase(Locale.ROOT);
      if (STYLE.matcher(name).matches() && VALUE.matcher(value).matches() && !low.contains("url") && !low.contains("expression") && !low.contains("image")) css.append(name).append(':').append(value).append(';');
    }
    if (!css.isEmpty()) e.attr("style", css.toString());
    if (name(e).equals("a")) {
      var link = link(href);
      if (link != null) e.attr("href", link).attr("target", "_blank").attr("rel", "noopener noreferrer nofollow");
    }
    if (name(e).equals("img")) {
      var low = src.strip().toLowerCase(Locale.ROOT);
      if (low.startsWith("cid:") && cid.containsKey(src.strip().substring(4))) e.attr("src", cid.get(src.strip().substring(4)));
      else if (low.matches("(?s)data:image/(png|gif|jpeg|webp);base64,[a-z0-9+/=\\s]*")) e.attr("src", src);
      else if (low.startsWith("https://") || low.startsWith("http://")) { remote[0] = true; if (images) e.attr("src", src.strip()); }
      if (!e.hasAttr("src") && e.attr("alt").isBlank()) e.remove();
    }
  }
  private static String link(String href) {
    try {
      var h = href.strip();
      var scheme = URI.create(h.replace(" ", "%20").replaceAll("[|{}\"<>^`\\\\]", "_")).getScheme();
      return scheme != null && Set.of("http", "https", "mailto", "tel").contains(scheme.toLowerCase(Locale.ROOT)) ? h : null;
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  public static String text(String html) {
    var doc = Jsoup.parse(html);
    doc.select("style, script, head, title, blockquote.gmail_quote").remove();
    for (var e : doc.select("br, p, div, tr, li, h1, h2, h3, h4, blockquote, pre")) e.before(new TextNode("\n"));
    for (var e : doc.select("p")) e.before(new TextNode("\n"));
    for (var e : doc.select("td, th")) e.append(" ");
    return doc.body().wholeText().replace('\u00a0', ' ').replaceAll("[\\u200b-\\u200f\\u034f\\u00ad\\ufeff]", "").replaceAll("[ \\t]+", " ").replaceAll(" ?\\n ?", "\n").replaceAll("\\n{3,}", "\n\n").strip();
  }
  static String escape(String s) { return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;"); }
}
