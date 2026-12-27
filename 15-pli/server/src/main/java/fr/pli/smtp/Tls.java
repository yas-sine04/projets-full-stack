package fr.pli.smtp;

import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;
import java.util.Locale;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/** Le certificat du serveur, relu quand il est renouvelé. À défaut, un certificat signé par lui-même. */
public final class Tls {
  private static final char[] NONE = "changeit".toCharArray();
  private final Path certificate, key;
  private volatile SSLContext context;
  private volatile long read;
  public final boolean selfSigned;

  public Tls(String certificate, String key, String host) throws IOException, GeneralSecurityException {
    selfSigned = certificate == null || certificate.isBlank();
    this.certificate = selfSigned ? null : Path.of(certificate);
    this.key = selfSigned ? null : Path.of(key);
    context = selfSigned ? make(host) : load();
  }

  private SSLContext load() throws IOException, GeneralSecurityException {
    read = Files.getLastModifiedTime(certificate).toMillis();
    var pem = Files.readString(key, StandardCharsets.US_ASCII);
    if (!pem.contains("BEGIN PRIVATE KEY")) throw new IOException("La clé " + key + " doit être au format PKCS#8 (BEGIN PRIVATE KEY)");
    var spec = new PKCS8EncodedKeySpec(Base64.getMimeDecoder().decode(pem.replaceAll("(?s).*?-----BEGIN PRIVATE KEY-----|-----END.*", "")));
    java.security.PrivateKey secret;
    try { secret = KeyFactory.getInstance("RSA").generatePrivate(spec); } catch (GeneralSecurityException e) { secret = KeyFactory.getInstance("EC").generatePrivate(spec); }
    try (var in = Files.newInputStream(certificate)) {
      var store = KeyStore.getInstance("PKCS12");
      store.load(null, null);
      store.setKeyEntry("pli", secret, NONE, CertificateFactory.getInstance("X.509").generateCertificates(in).toArray(X509Certificate[]::new));
      return context(store);
    }
  }
  private static SSLContext make(String host) throws IOException, GeneralSecurityException {
    var dir = Files.createTempDirectory("pli-tls");
    var file = dir.resolve("cle.p12");
    try {
      var name = host.replaceAll("[^A-Za-z0-9.-]", "");
      var p = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(), "-genkeypair", "-alias", "pli", "-keyalg", "EC", "-groupname", "secp256r1", "-validity", "3650", "-dname", "CN=" + name, "-ext", "san=dns:" + name + ",dns:localhost", "-storetype", "PKCS12", "-keystore", file.toString(), "-storepass", "changeit").redirectErrorStream(true).start();
      var said = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
      if (p.waitFor() != 0) throw new IOException("Certificat impossible à créer : " + said);
      try (InputStream in = Files.newInputStream(file)) { var store = KeyStore.getInstance("PKCS12"); store.load(in, NONE); return context(store); }
    } catch (InterruptedException e) {
      throw new IOException(e);
    } finally {
      Files.deleteIfExists(file);
      Files.deleteIfExists(dir);
    }
  }
  private static SSLContext context(KeyStore store) throws GeneralSecurityException {
    var keys = KeyManagerFactory.getInstance("PKIX");
    keys.init(store, NONE);
    var c = SSLContext.getInstance("TLS");
    c.init(keys.getKeyManagers(), null, null);
    return c;
  }

  public Socket server(Socket plain) throws IOException {
    try {
      if (!selfSigned && Files.getLastModifiedTime(certificate).toMillis() != read) context = load();
    } catch (IOException | GeneralSecurityException e) {
      org.slf4j.LoggerFactory.getLogger(Tls.class).warn("Certificat renouvelé illisible, l'ancien reste en service : {}", e.getMessage());
    }
    var s = (SSLSocket) context.getSocketFactory().createSocket(plain, null, true);
    s.startHandshake();
    return s;
  }

  /** Vers un autre serveur. strict : son certificat doit être bon, comme pour un site web. */
  public static Socket client(Socket plain, String host, boolean strict) throws IOException {
    try {
      var c = SSLContext.getInstance("TLS");
      // Entre serveurs de courrier, le chiffrement est au mieux : un certificat inconnu vaut mieux que du texte en clair.
      c.init(null, strict ? null : new TrustManager[] {new X509TrustManager() {
        @Override public void checkClientTrusted(X509Certificate[] chain, String type) {}
        @Override public void checkServerTrusted(X509Certificate[] chain, String type) {}
        @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
      }}, null);
      var s = (SSLSocket) c.getSocketFactory().createSocket(plain, host.toLowerCase(Locale.ROOT), plain.getPort(), true);
      if (strict) { var p = s.getSSLParameters(); p.setEndpointIdentificationAlgorithm("HTTPS"); s.setSSLParameters(p); }
      s.startHandshake();
      return s;
    } catch (GeneralSecurityException e) {
      throw new IOException(e);
    }
  }
}
