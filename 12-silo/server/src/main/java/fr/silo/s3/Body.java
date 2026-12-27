package fr.silo.s3;

import fr.silo.core.Checksums;
import fr.silo.core.Refused;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/**
 * Corps d'une demande, rendu en clair et vérifié à mesure : longueur annoncée, empreintes, signatures des morceaux.
 *
 * <p>La dernière lecture échoue si quoi que ce soit ne concorde pas. L'appelant n'a donc qu'à lire jusqu'au bout avant
 * de garder le contenu.
 */
final class Body extends InputStream {
  private final InputStream in;
  private final Signature.Verified verified;
  private final long expected;
  private final boolean chunked;
  private final boolean signedChunks;
  private final MessageDigest md5 = Checksums.sha("MD5");
  private final MessageDigest sha256;
  private final String wantedMd5;
  private final Map<String, String> trailers = new LinkedHashMap<>();
  /** Empreinte demandée par le client, ou null. */
  final String algorithm;
  private final Checksums.Sum sum;
  private String wantedSum;
  private String sumValue;
  private String etag;
  private long received;
  private long left;
  private String previous;
  private String chunkSignature;
  private MessageDigest chunkSum;
  private boolean started;
  private boolean finished;

  /** fallback : empreinte à calculer si le client n'en annonce aucune. */
  Body(InputStream in, Signature.Verified verified, Function<String, String> header, String fallback) {
    this.in = in;
    this.verified = verified;
    chunked = verified.payload().startsWith("STREAMING-");
    signedChunks = verified.payload().startsWith("STREAMING-AWS4-HMAC-SHA256-PAYLOAD");
    if (chunked && !signedChunks && !verified.payload().equals("STREAMING-UNSIGNED-PAYLOAD-TRAILER")) throw Refused.request("Ce type de corps n'est pas pris en charge.");
    String length = header.apply(chunked ? "x-amz-decoded-content-length" : "content-length");
    if (length == null) throw new Refused(411, "MissingContentLength", "La longueur du contenu doit être annoncée.");
    try { expected = Long.parseLong(length.trim()); } catch (NumberFormatException e) { throw Refused.argument("Longueur illisible."); }
    if (expected < 0) throw Refused.argument("Longueur négative.");
    if (expected > 5L << 30) throw new Refused(400, "EntityTooLarge", "Un envoi ne peut pas dépasser 5 Gio : utilisez l'envoi en plusieurs parties.");
    wantedMd5 = header.apply("content-md5");
    boolean whole = !chunked && !verified.payload().equals("UNSIGNED-PAYLOAD");
    if (whole && !verified.payload().matches("[0-9a-f]{64}")) throw Refused.argument("x-amz-content-sha256 est mal écrit.");
    sha256 = whole ? Checksums.sha("SHA-256") : null;
    String found = null;
    String trailer = header.apply("x-amz-trailer");
    for (String a : Checksums.ALL) {
      String name = "x-amz-checksum-" + a.toLowerCase(Locale.ROOT);
      if (header.apply(name) != null) { found = a; wantedSum = header.apply(name); }
      else if (trailer != null && trailer.trim().equalsIgnoreCase(name)) found = a;
    }
    algorithm = found != null ? found : fallback;
    sum = algorithm == null ? null : Checksums.of(algorithm);
    previous = verified.signature();
  }

  /** MD5 du contenu, connu une fois tout lu. */
  String etag() { return etag; }
  String sum() { return sumValue; }
  long length() { return expected; }

  @Override
  public int read() throws IOException {
    byte[] one = new byte[1];
    return read(one, 0, 1) < 0 ? -1 : one[0] & 255;
  }

  @Override
  public int read(byte[] bytes, int offset, int length) throws IOException {
    if (length == 0) return 0;
    if (finished) return -1;
    int read;
    try {
      read = chunked ? readChunk(bytes, offset, length) : in.read(bytes, offset, (int) Math.min(length, Math.max(1, expected - received)));
    } catch (EOFException e) {
      read = -1;
    }
    if (read < 0) { finish(); return -1; }
    received += read;
    if (received > expected) throw incomplete();
    // MD5 et SHA-256 sont calculés ici, morceau par morceau, là où les octets sont encore dans le cache du processeur.
    md5.update(bytes, offset, read);
    if (sha256 != null) sha256.update(bytes, offset, read);
    if (sum != null) {
      if (offset == 0) sum.update(bytes, read);
      else sum.update(java.util.Arrays.copyOfRange(bytes, offset, offset + read), read);
    }
    return read;
  }

  private void finish() {
    finished = true;
    if (received != expected) throw incomplete();
    byte[] digest = md5.digest();
    etag = HexFormat.of().formatHex(digest);
    if (wantedMd5 != null) {
      byte[] wanted;
      try { wanted = Base64.getDecoder().decode(wantedMd5.trim()); } catch (IllegalArgumentException e) { wanted = new byte[0]; }
      if (wanted.length != 16) throw new Refused(400, "InvalidDigest", "Content-MD5 est mal écrit.");
      if (!MessageDigest.isEqual(wanted, digest)) throw new Refused(400, "BadDigest", "Le contenu reçu ne correspond pas à Content-MD5.");
    }
    if (sha256 != null && !HexFormat.of().formatHex(sha256.digest()).equals(verified.payload())) {
      throw new Refused(400, "XAmzContentSHA256Mismatch", "Le contenu reçu ne correspond pas à x-amz-content-sha256.");
    }
    if (sum != null) {
      sumValue = sum.base64();
      String wanted = wantedSum != null ? wantedSum : trailers.get("x-amz-checksum-" + algorithm.toLowerCase(Locale.ROOT));
      if (wanted != null && !wanted.trim().equals(sumValue)) throw new Refused(400, "BadDigest", "Le contenu reçu ne correspond pas à l'empreinte " + algorithm + ".");
    }
  }

  private static Refused incomplete() { return new Refused(400, "IncompleteBody", "Le contenu reçu n'a pas la longueur annoncée."); }
  private static Refused malformed() { return new Refused(400, "IncompleteBody", "Le contenu est mal découpé."); }

  // Un morceau : « taille en hexadécimal[;chunk-signature=…]\r\n », les octets, « \r\n ». Le dernier est de taille 0.

  private int readChunk(byte[] bytes, int offset, int length) throws IOException {
    if (left == 0 && !nextChunk()) return -1;
    int read = in.read(bytes, offset, (int) Math.min(length, left));
    if (read < 0) throw incomplete();
    if (chunkSum != null) chunkSum.update(bytes, offset, read);
    left -= read;
    return read;
  }

  private boolean nextChunk() throws IOException {
    if (started) {
      if (!line().isEmpty()) throw malformed();
      check();
    }
    started = true;
    String head = line();
    int cut = head.indexOf(';');
    try { left = Long.parseLong(cut < 0 ? head : head.substring(0, cut), 16); } catch (NumberFormatException e) { throw malformed(); }
    if (left < 0) throw malformed();
    if (signedChunks) {
      chunkSignature = cut < 0 || !head.startsWith("chunk-signature=", cut + 1) ? "" : head.substring(cut + 17);
      chunkSum = Checksums.sha("SHA-256");
    }
    if (left > 0) return true;
    check();
    StringBuilder signed = new StringBuilder();
    String signature = null;
    for (String l; !(l = lineOrEnd()).isEmpty(); ) {
      int colon = l.indexOf(':');
      if (colon < 0 || trailers.size() > 10) throw malformed();
      String name = l.substring(0, colon).trim().toLowerCase(Locale.ROOT), value = l.substring(colon + 1).trim();
      if (name.equals("x-amz-trailer-signature")) signature = value;
      else { trailers.put(name, value); signed.append(name).append(':').append(value).append('\n'); }
    }
    if (signedChunks && verified.payload().endsWith("-TRAILER")) {
      if (!Signature.next(verified, previous, "TRAILER", Signature.sha256(signed.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8))).equals(signature)) throw mismatch();
    }
    return false;
  }

  private void check() {
    if (chunkSum == null) return;
    String wanted = Signature.next(verified, previous, "PAYLOAD", HexFormat.of().formatHex(chunkSum.digest()));
    if (!MessageDigest.isEqual(wanted.getBytes(), chunkSignature.getBytes())) throw mismatch();
    previous = wanted;
    chunkSum = null;
  }

  private static Refused mismatch() { return new Refused(403, "SignatureDoesNotMatch", "La signature d'un morceau du contenu ne correspond pas."); }

  private String line() throws IOException {
    String line = lineOrEnd();
    if (line == null) throw malformed();
    return line;
  }

  /** Ligne terminée par \r\n. La fin du corps vaut une ligne vide : certains clients omettent la dernière. */
  private String lineOrEnd() throws IOException {
    StringBuilder line = new StringBuilder();
    for (int c; (c = in.read()) >= 0; ) {
      if (c == '\r') { if (in.read() != '\n') throw malformed(); return line.toString(); }
      if (line.length() > 4096) throw malformed();
      line.append((char) c);
    }
    if (line.length() > 0) throw malformed();
    return "";
  }
}
