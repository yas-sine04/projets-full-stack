package fr.enclume.text;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.node.AbstractVisitor;
import org.commonmark.node.Image;
import org.commonmark.node.Link;
import org.commonmark.node.Node;
import org.commonmark.node.StrongEmphasis;
import org.commonmark.node.Text;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;

/** Markdown vers HTML. Le HTML écrit par les gens est échappé et les adresses javascript: sont retirées. */
public final class Markdown {
  private static final List<org.commonmark.Extension> EXTENSIONS = List.of(TablesExtension.create());
  private static final Parser PARSER = Parser.builder().extensions(EXTENSIONS).build();
  private static final HtmlRenderer RENDERER = HtmlRenderer.builder().extensions(EXTENSIONS).escapeHtml(true).sanitizeUrls(true).softbreak("<br>\n")
      // Un bloc de code peut défiler : il doit être atteignable au clavier.
      .attributeProviderFactory(c -> (node, tag, attributes) -> {
        if (tag.equals("pre")) attributes.put("tabindex", "0");
      }).build();
  private static final Pattern REFERENCE = Pattern.compile("(?<![\\w/&])(?:#(\\d{1,9})\\b|@([a-z0-9](?:[a-z0-9-]{0,37}[a-z0-9])?)(?![\\w-]))|https?://[^\\s<>\"]+[^\\s<>\".,;:!?)']");

  /** Dépôt où le texte est affiché ; ref et folder servent aux liens relatifs d'un fichier, sinon null. */
  public record Context(String repository, String ref, String folder) {}

  private Markdown() {}

  public static String html(String markdown, Context context) {
    if (markdown.isBlank()) return "";
    var document = PARSER.parse(markdown);
    document.accept(new Linker(context));
    return RENDERER.render(document);
  }

  public static Set<String> mentions(String markdown) {
    var found = new TreeSet<String>();
    PARSER.parse(markdown).accept(new AbstractVisitor() {
      @Override
      public void visit(Text text) {
        REFERENCE.matcher(text.getLiteral()).results().map(m -> m.group(2)).filter(java.util.Objects::nonNull).forEach(found::add);
      }
    });
    return found;
  }

  private static final class Linker extends AbstractVisitor {
    private final Context context;

    Linker(Context context) {
      this.context = context;
    }

    @Override
    public void visit(Link link) {
      if (context.ref() != null) link.setDestination(resolve(link.getDestination(), "/" + context.repository() + "/fichier"));
    }

    @Override
    public void visit(Image image) {
      if (context.ref() != null) image.setDestination(resolve(image.getDestination(), "/api/repos/" + context.repository() + "/raw"));
    }

    private String resolve(String destination, String page) {
      if (destination.isEmpty() || destination.startsWith("#") || destination.startsWith("/") || destination.matches("(?s)[a-zA-Z][a-zA-Z0-9+.-]*:.*")) return destination;
      var path = destination.replaceFirst("[#?].*", "");
      try {
        var target = Path.of("/" + context.folder()).resolve(path).normalize().toString().substring(1);
        return page + "?ref=" + encode(context.ref()) + "&path=" + encode(target);
      } catch (java.nio.file.InvalidPathException e) {
        return destination;
      }
    }

    @Override
    public void visit(Text text) {
      var literal = text.getLiteral();
      Matcher found = REFERENCE.matcher(literal);
      int done = 0;
      Node last = text;
      while (found.find()) {
        last = after(last, new Text(literal.substring(done, found.start())));
        Node node;
        if (found.group(1) != null) node = new Link("/" + context.repository() + "/tickets/" + found.group(1), null);
        else if (found.group(2) != null) node = new StrongEmphasis();
        else node = new Link(found.group(), null);
        node.appendChild(new Text(found.group()));
        last = after(last, node);
        done = found.end();
      }
      if (done == 0) return;
      after(last, new Text(literal.substring(done)));
      text.unlink();
    }

    private static Node after(Node node, Node added) {
      node.insertAfter(added);
      return added;
    }
  }

  private static String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }
}
