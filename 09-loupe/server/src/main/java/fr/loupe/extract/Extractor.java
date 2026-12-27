package fr.loupe.extract;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Lit chaque fichier dans un programme à part. Un document piégé ou abîmé peut occuper toute la mémoire ou tourner sans
 * fin : il ne perd alors que ce programme, qui n'a ni mot de passe de la base, ni accès aux autres requêtes.
 */
public final class Extractor {
  private final int seconds;

  public Extractor(int seconds) {
    this.seconds = seconds;
  }

  public Extract read(Path file) throws UnreadableException, IOException, InterruptedException {
    var java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
    var builder = new ProcessBuilder(java, "-Xmx512m", "-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1", "-Djava.awt.headless=true", "-cp", System.getProperty("java.class.path"), Extractor.class.getName(), file.toAbsolutePath().toString());
    builder.environment().clear();
    builder.environment().put("LC_ALL", "C.UTF-8");
    var process = builder.redirectError(ProcessBuilder.Redirect.DISCARD).start();
    var watchdog = Thread.ofVirtual().start(() -> {
      try {
        if (!process.waitFor(seconds, TimeUnit.SECONDS)) process.destroyForcibly();
      } catch (InterruptedException e) {
        process.destroyForcibly();
      }
    });
    try (var in = new DataInputStream(new BufferedInputStream(process.getInputStream()))) {
      return receive(in);
    } catch (IOException e) {
      // Il s'est arrêté sans finir sa réponse.
      throw new UnreadableException(process.waitFor() == 137 ? "Fichier trop long ou trop complexe à lire." : "Ce fichier est abîmé, ou trop complexe à lire.");
    } finally {
      watchdog.interrupt();
      process.destroyForcibly();
      process.waitFor();
    }
  }

  private static Extract receive(DataInputStream in) throws IOException, UnreadableException {
    if (!in.readBoolean()) throw new UnreadableException(text(in));
    var type = Type.values()[in.readInt()];
    var title = text(in);
    var day = in.readLong();
    var note = text(in);
    int count = in.readInt();
    var pages = new ArrayList<String>();
    for (int i = 0; i < count; i++) pages.add(text(in));
    return new Extract(type, title.isEmpty() ? null : title, day == Long.MIN_VALUE ? null : LocalDate.ofEpochDay(day), List.copyOf(pages), note.isEmpty() ? null : note);
  }

  private static String text(DataInputStream in) throws IOException {
    int length = in.readInt();
    if (length < 0 || length > 4 * Reader.MAX_TEXT) throw new IOException("Réponse invalide");
    return new String(in.readNBytes(length), StandardCharsets.UTF_8);
  }

  private static void text(DataOutputStream out, String text) throws IOException {
    var bytes = (text == null ? "" : text).getBytes(StandardCharsets.UTF_8);
    out.writeInt(bytes.length);
    out.write(bytes);
  }

  /** Le programme à part : écrit sa réponse sur la sortie standard. */
  public static void main(String[] args) throws IOException {
    var out = new DataOutputStream(new java.io.BufferedOutputStream(System.out));
    // Une bibliothèque bavarde ne doit pas se mêler à la réponse.
    System.setOut(new PrintStream(System.err));
    try {
      var result = Reader.read(Path.of(args[0]));
      out.writeBoolean(true);
      out.writeInt(result.type().ordinal());
      text(out, result.title());
      out.writeLong(result.day() == null ? Long.MIN_VALUE : result.day().toEpochDay());
      text(out, result.note());
      out.writeInt(result.pages().size());
      for (var page : result.pages()) text(out, page);
    } catch (UnreadableException e) {
      out.writeBoolean(false);
      text(out, e.getMessage());
    }
    out.flush();
    System.exit(0);
  }
}
