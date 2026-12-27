package fr.loupe.extract;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;
import org.apache.pdfbox.text.PDFTextStripper;
import org.jsoup.Jsoup;

/** Lit le texte d'un fichier, reconnu à son contenu et non à son nom. */
final class Reader {
  static final int MAX_TEXT = 2_000_000;
  /** Un fichier compressé de quelques ko peut en cacher des milliards. */
  private static final long MAX_ENTRY = 100_000_000;
  private static final String CUT = "Document très long : seul le début a été lu.";
  private static final String SCAN = "Aucun texte dans ce fichier, sans doute numérisé en images. Seul son titre peut être trouvé.";

  /** Fin de ligne au milieu d'une phrase : la suite commence par une minuscule, sans être un point de liste comme « a) ». */
  private static final String WRAPPED = "(?<=[\\p{L}\\p{N},;)»’'])[ \\t]*\\R(?=\\p{Ll})(?!\\p{Ll}[.)])";

  /** Assemble le texte, coupé à la limite. */
  private static final class Text {
    final List<String> pages = new ArrayList<>();
    final StringBuilder page = new StringBuilder();
    int total;

    void add(String text) {
      page.append(text, 0, Math.min(text.length(), Math.max(0, MAX_TEXT - total)));
      total += text.length();
    }

    boolean full() {
      return total >= MAX_TEXT;
    }

    void endPage() {
      pages.add(clean(page.toString()));
      page.setLength(0);
    }

    Extract toExtract(Type type, String title, LocalDate day) {
      boolean empty = pages.stream().allMatch(String::isBlank);
      return new Extract(type, title == null || title.isBlank() ? null : clean(title).replaceAll("\\s+", " "), day, pages, full() ? CUT : empty ? type == Type.PDF ? SCAN : "Ce fichier ne contient pas de texte." : null);
    }
  }

  private Reader() {}

  static Extract read(Path file) throws IOException, UnreadableException {
    byte[] head;
    try (var in = Files.newInputStream(file)) {
      head = in.readNBytes(1024);
    }
    // La norme tolère quelques octets avant l'en-tête.
    if (new String(head, StandardCharsets.ISO_8859_1).contains("%PDF-")) return pdf(file);
    if (head.length > 3 && head[0] == 'P' && head[1] == 'K') return zip(file);
    if (head.length > 3 && (head[0] & 0xff) == 0xd0 && (head[1] & 0xff) == 0xcf) throw new UnreadableException("Ancien format Office. Enregistrez-le en .docx ou en PDF, puis ajoutez-le de nouveau.");
    return text(file);
  }

  private static Extract pdf(Path file) throws IOException, UnreadableException {
    try (var document = Loader.loadPDF(file.toFile())) {
      var text = new Text();
      var stripper = new PDFTextStripper();
      for (int i = 1; i <= document.getNumberOfPages() && !text.full(); i++) {
        stripper.setStartPage(i);
        stripper.setEndPage(i);
        // Réunit les mots coupés en fin de ligne.
        text.add(stripper.getText(document).replaceAll("(\\p{L})[-\u00AD]\\R(\\p{Ll})", "$1$2").replaceAll(WRAPPED, " "));
        text.endPage();
      }
      var info = document.getDocumentInformation();
      var created = info.getCreationDate();
      return text.toExtract(Type.PDF, info.getTitle(), created == null ? null : plausible(created.toInstant().atZone(ZoneId.systemDefault()).toLocalDate()));
    } catch (InvalidPasswordException e) {
      throw new UnreadableException("Ce PDF est protégé par un mot de passe.");
    }
  }

  // Documents Office et OpenDocument : une archive de fichiers XML

  private static Extract zip(Path file) throws IOException, UnreadableException {
    try (var zip = new ZipFile(file.toFile())) {
      var text = new Text();
      if (zip.getEntry("word/document.xml") != null) {
        walk(zip, zip.getEntry("word/document.xml"), text, Set.of("t"), Set.of("p"), "pageBreak");
        text.endPage();
        return office(zip, text, Type.WORD);
      }
      if (zip.getEntry("ppt/presentation.xml") != null) {
        var slides = zip.stream().filter(e -> e.getName().matches("ppt/slides/slide\\d{1,6}\\.xml")).sorted(Comparator.comparingInt(e -> Integer.parseInt(e.getName().replaceAll("\\D", "")))).toList();
        for (var slide : slides) {
          if (text.full()) break;
          walk(zip, slide, text, Set.of("t"), Set.of("p"), "");
          text.endPage();
        }
        return office(zip, text, Type.SLIDES);
      }
      if (zip.getEntry("content.xml") != null && zip.getEntry("mimetype") != null) {
        walk(zip, zip.getEntry("content.xml"), text, null, Set.of("p", "h"), "");
        text.endPage();
        return text.toExtract(Type.OPEN_DOCUMENT, property(zip, "meta.xml", "title"), day(property(zip, "meta.xml", "creation-date")));
      }
      throw new UnreadableException("Ce format n'est pas pris en charge.");
    } catch (ZipException e) {
      throw new UnreadableException("Ce fichier est abîmé.");
    } catch (XMLStreamException e) {
      throw new UnreadableException("Ce document est abîmé ou dépasse la taille permise.");
    }
  }

  private static Extract office(ZipFile zip, Text text, Type type) throws IOException, XMLStreamException {
    return text.toExtract(type, property(zip, "docProps/core.xml", "title"), day(property(zip, "docProps/core.xml", "created")));
  }

  private static XMLInputFactory xml() {
    var factory = XMLInputFactory.newDefaultFactory();
    // Ni fichier local, ni adresse réseau, ni entité répétée à l'infini.
    factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
    factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
    return factory;
  }

  private static InputStream limited(ZipFile zip, ZipEntry entry) throws IOException {
    return new java.io.FilterInputStream(zip.getInputStream(entry)) {
      private long left = MAX_ENTRY;

      @Override
      public int read() throws IOException {
        int b = super.read();
        if (b >= 0 && --left < 0) throw new IOException("Contenu décompressé trop gros");
        return b;
      }

      @Override
      public int read(byte[] target, int from, int length) throws IOException {
        int n = super.read(target, from, length);
        if (n > 0 && (left -= n) < 0) throw new IOException("Contenu décompressé trop gros");
        return n;
      }
    };
  }

  /** inside : balises dont on garde le texte, null pour toutes. blocks : celles qui finissent un paragraphe. */
  private static void walk(ZipFile zip, ZipEntry entry, Text text, Set<String> inside, Set<String> blocks, String page) throws IOException, XMLStreamException {
    try (var in = limited(zip, entry)) {
      var reader = xml().createXMLStreamReader(in);
      int depth = 0;
      while (reader.hasNext() && !text.full()) {
        switch (reader.next()) {
          case XMLStreamConstants.START_ELEMENT -> {
            var name = reader.getLocalName();
            if (inside != null && inside.contains(name) || inside == null && blocks.contains(name)) depth++;
            if (name.equals("tab") || name.equals("s")) text.add(" ");
            if (name.equals("br") || name.equals("line-break")) {
              if (!page.isEmpty() && "page".equals(reader.getAttributeValue(null, "type")) || "page".equals(type(reader))) text.endPage();
              else text.add("\n");
            }
          }
          case XMLStreamConstants.END_ELEMENT -> {
            var name = reader.getLocalName();
            if (inside != null && inside.contains(name) || inside == null && blocks.contains(name)) depth--;
            if (blocks.contains(name)) text.add("\n");
          }
          case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA -> {
            if (depth > 0) text.add(reader.getText());
          }
          default -> {}
        }
      }
    }
  }

  /** Attribut w:type, quel que soit son espace de noms. */
  private static String type(javax.xml.stream.XMLStreamReader reader) {
    for (int i = 0; i < reader.getAttributeCount(); i++) if (reader.getAttributeLocalName(i).equals("type")) return reader.getAttributeValue(i);
    return null;
  }

  private static String property(ZipFile zip, String file, String name) throws IOException, XMLStreamException {
    var entry = zip.getEntry(file);
    if (entry == null) return null;
    try (var in = limited(zip, entry)) {
      var reader = xml().createXMLStreamReader(in);
      while (reader.hasNext()) if (reader.next() == XMLStreamConstants.START_ELEMENT && reader.getLocalName().equals(name)) return reader.getElementText();
    }
    return null;
  }

  private static LocalDate day(String text) {
    try {
      return text == null || text.length() < 10 ? null : plausible(LocalDate.parse(text.substring(0, 10)));
    } catch (DateTimeParseException e) {
      return null;
    }
  }

  /** Beaucoup de fichiers portent une date par défaut absurde. */
  private static LocalDate plausible(LocalDate day) {
    return day.getYear() < 1985 || day.isAfter(LocalDate.now().plusDays(1)) ? null : day;
  }

  // Texte simple et HTML

  private static Extract text(Path file) throws IOException, UnreadableException {
    var bytes = Files.readAllBytes(file);
    var content = decode(bytes);
    var text = new Text();
    if (content.stripLeading().regionMatches(true, 0, "<!doctype html", 0, 14) || content.stripLeading().regionMatches(true, 0, "<html", 0, 5)) {
      var page = Jsoup.parse(new ByteArrayInputStream(bytes), null, "");
      page.select("script, style, noscript, template").remove();
      text.add(page.body().wholeText().replaceAll("[ \\t]+", " ").replaceAll("\\s*\\n\\s*\\n\\s*", "\n\n"));
      text.endPage();
      return text.toExtract(Type.HTML, page.title(), null);
    }
    for (var page : content.split("\f")) {
      if (text.full()) break;
      text.add(page);
      text.endPage();
    }
    return text.toExtract(Type.TEXT, null, null);
  }

  private static String decode(byte[] bytes) throws UnreadableException {
    if (bytes.length > 1 && (bytes[0] & 0xff) == 0xff && (bytes[1] & 0xff) == 0xfe) return new String(bytes, StandardCharsets.UTF_16);
    for (byte b : bytes) if (b == 0) throw new UnreadableException("Ce format n'est pas pris en charge.");
    try {
      var text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
      return text.startsWith("\uFEFF") ? text.substring(1) : text;
    } catch (CharacterCodingException e) {
      return new String(bytes, Charset.forName("windows-1252"));
    }
  }

  /** PostgreSQL refuse le caractère nul, et le saut de page sépare déjà les pages. */
  static String clean(String text) {
    return text.replaceAll("\\r\\n?", "\n").replaceAll("[\\p{Cntrl}&&[^\\n\\t]]|\\p{Cs}|\u00AD", "").replace('\u00A0', ' ').strip();
  }
}
