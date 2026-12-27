package fr.pli.smtp;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/** Une ligne à la fois sur une connexion. Un caractère vaut un octet, sauf mention contraire. */
public final class Wire implements AutoCloseable {
  public static final class TooLong extends IOException {
    private static final long serialVersionUID = 1;
    TooLong() { super("ligne trop longue"); }
  }
  private Socket socket;
  private InputStream in;
  private OutputStream out;

  public Wire(Socket socket) throws IOException { use(socket); }
  private void use(Socket s) throws IOException { socket = s; in = new BufferedInputStream(s.getInputStream(), 16_384); out = new java.io.BufferedOutputStream(s.getOutputStream(), 16_384); }
  public Socket socket() { return socket; }
  public boolean secure() { return socket instanceof javax.net.ssl.SSLSocket; }

  /** À vérifier avant de passer en TLS : ce qui a été glissé en clair derrière la commande ne doit pas être exécuté ensuite. */
  public void nothingPending() throws IOException { if (in.available() > 0) throw new IOException("données en clair après STARTTLS"); }
  public void upgrade(Socket tls) throws IOException { use(tls); }

  /** Jusqu'au retour à la ligne, exclu. null : l'autre a raccroché. */
  public String line(int max) throws IOException {
    var b = new ByteArrayOutputStream(80);
    while (true) {
      int c = in.read();
      if (c < 0) { if (b.size() == 0) return null; throw new EOFException(); }
      if (c == '\n') break;
      if (b.size() >= max) throw new TooLong();
      b.write(c);
    }
    var s = b.toString(StandardCharsets.ISO_8859_1);
    return s.endsWith("\r") ? s.substring(0, s.length() - 1) : s;
  }
  public byte[] bytes(int n) throws IOException { var b = in.readNBytes(n); if (b.length < n) throw new EOFException(); return b; }
  public void skip(long n) throws IOException { in.skipNBytes(n); }

  public record Data(byte[] bytes, boolean tooBig, boolean badLines) {}
  /**
   * Le message après DATA. Seul CR LF . CR LF le termine : accepter autre chose permettrait de cacher un second message
   * dans le premier, sous une autre identité.
   */
  public Data data(int max) throws IOException {
    var b = new ByteArrayOutputStream(8192);
    boolean bad = false;
    long total = 0;
    // 0 début de ligne, 1 dans la ligne, 2 après CR, 3 après un point en début de ligne, 4 après ce point puis CR
    int state = 0;
    while (true) {
      int c = in.read();
      if (c < 0) throw new EOFException();
      total++;
      switch (state) {
        case 0 -> { if (c == '.') { state = 3; continue; } }
        case 2 -> { if (c != '\n') bad = true; }
        case 3 -> { if (c == '\r') { state = 4; continue; } }
        case 4 -> { if (c == '\n') return new Data(b.toByteArray(), total > max, bad); bad = true; if (total <= max) b.write('\r'); }
        default -> {}
      }
      if (c == '\n' && state != 2) bad = true;
      if (total <= max) b.write(c);
      state = c == '\r' ? 2 : c == '\n' && state == 2 ? 0 : 1;
      if (total > 4L * max) throw new IOException("message sans fin");
    }
  }

  public Wire write(String s) throws IOException { out.write(s.getBytes(StandardCharsets.ISO_8859_1)); return this; }
  public Wire write(byte[] b, int from, int n) throws IOException { out.write(b, from, n); return this; }
  public void flush() throws IOException { out.flush(); }
  public void say(String line) throws IOException { write(line).write("\r\n"); flush(); }
  /** Texte accentué, en UTF-8. */
  public void sayText(String line) throws IOException { out.write((line + "\r\n").getBytes(StandardCharsets.UTF_8)); flush(); }
  @Override public void close() { try { socket.close(); } catch (IOException e) { /* déjà fermée */ } }
}
