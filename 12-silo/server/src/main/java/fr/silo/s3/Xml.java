package fr.silo.s3;

import fr.silo.core.Refused;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

/** Petit rédacteur et petit lecteur de XML : S3 n'en demande pas plus. */
final class Xml {
  private final StringBuilder out = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
  private final java.util.ArrayDeque<String> open = new java.util.ArrayDeque<>();

  static Xml root(String name) { return new Xml().openRoot(name); }

  private Xml openRoot(String name) {
    out.append('<').append(name).append(name.equals("Error") ? ">" : " xmlns=\"http://s3.amazonaws.com/doc/2006-03-01/\">");
    open.push(name);
    return this;
  }

  Xml open(String name) { out.append('<').append(name).append('>'); open.push(name); return this; }
  Xml close() { out.append("</").append(open.pop()).append('>'); return this; }

  /** Rien si la valeur est null. */
  Xml put(String name, Object value) {
    if (value == null) return this;
    out.append('<').append(name).append('>');
    String text = value.toString();
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      switch (c) {
        case '<' -> out.append("&lt;");
        case '>' -> out.append("&gt;");
        case '&' -> out.append("&amp;");
        case '"' -> out.append("&quot;");
        default -> { if (c < 32) out.append("&#").append((int) c).append(';'); else out.append(c); }
      }
    }
    out.append("</").append(name).append('>');
    return this;
  }

  byte[] bytes() {
    while (!open.isEmpty()) close();
    return out.toString().getBytes(StandardCharsets.UTF_8);
  }

  // ---------------------------------------------------------------- lecture

  static Element parse(byte[] bytes, String root) {
    try {
      DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
      factory.setNamespaceAware(true);
      // Ni document extérieur, ni entités : un fichier piégé n'a rien à quoi se raccrocher.
      factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
      factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
      var builder = factory.newDocumentBuilder();
      builder.setErrorHandler(null);
      Element element = builder.parse(new ByteArrayInputStream(bytes)).getDocumentElement();
      if (!element.getLocalName().equals(root)) throw malformed();
      return element;
    } catch (ParserConfigurationException e) {
      throw new IllegalStateException(e);
    } catch (org.xml.sax.SAXException | java.io.IOException e) {
      throw malformed();
    }
  }

  static List<Element> all(Element parent, String name) {
    List<Element> found = new ArrayList<>();
    for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) if (n instanceof Element e && name.equals(e.getLocalName())) found.add(e);
    return found;
  }

  /** Texte au bout du chemin, ou null. */
  static String text(Element parent, String... path) {
    Element at = parent;
    for (String name : path) {
      List<Element> next = all(at, name);
      if (next.isEmpty()) return null;
      at = next.getFirst();
    }
    return at.getTextContent();
  }

  static Refused malformed() { return new Refused(400, "MalformedXML", "Le XML reçu n'est pas celui attendu."); }
}
