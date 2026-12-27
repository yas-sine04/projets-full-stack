package fr.silo.s3;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import fr.silo.core.Change.AccessKey;
import fr.silo.core.Refused;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Les exemples chiffrés de la documentation d'Amazon. */
class SignatureTest {
  private static final AccessKey KEY = new AccessKey("AKIAIOSFODNN7EXAMPLE", "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY", "", true, null, 0);
  private static final Instant THEN = Instant.parse("2013-05-24T00:00:00Z");
  private static final String CREDENTIAL = "AKIAIOSFODNN7EXAMPLE/20130524/us-east-1/s3/aws4_request";

  private static Signature.Verified verify(String method, String path, String query, Map<String, String> headers, Instant now) {
    return Signature.verify(new Signature.Call(method, path, Uri.query(query), headers::get), id -> id.equals(KEY.id()) ? KEY : null, now);
  }

  @Test
  void acceptsTheSignedHeaderExample() {
    Map<String, String> headers = new HashMap<>(Map.of("host", "examplebucket.s3.amazonaws.com", "range", "bytes=0-9", "x-amz-date", "20130524T000000Z", "x-amz-content-sha256", Signature.EMPTY,
        "authorization", "AWS4-HMAC-SHA256 Credential=" + CREDENTIAL + ",SignedHeaders=host;range;x-amz-content-sha256;x-amz-date,Signature=f0e8bdb87c964420e857bd35b5d6ed310bd44f0170aba48dd91039c6036bdb41"));
    assertThat(verify("GET", "/test.txt", null, headers, THEN).key()).isEqualTo(KEY);
    assertThatThrownBy(() -> verify("GET", "/test.txt", null, headers, THEN.plusSeconds(1000))).hasMessageContaining("horloge");
    assertThatThrownBy(() -> verify("GET", "/autre.txt", null, headers, THEN)).hasMessageContaining("signature");
    assertThatThrownBy(() -> verify("DELETE", "/test.txt", null, headers, THEN)).isInstanceOf(Refused.class);
    headers.put("range", "bytes=0-99");
    assertThatThrownBy(() -> verify("GET", "/test.txt", null, headers, THEN)).isInstanceOf(Refused.class);
  }

  @Test
  void acceptsTheLinkExampleUntilItExpires() {
    String query = "X-Amz-Algorithm=AWS4-HMAC-SHA256&X-Amz-Credential=AKIAIOSFODNN7EXAMPLE%2F20130524%2Fus-east-1%2Fs3%2Faws4_request&X-Amz-Date=20130524T000000Z&X-Amz-Expires=86400&X-Amz-SignedHeaders=host&X-Amz-Signature=aeeed9bbccd4d02ee5c0109b86d86835f995330da4c265957d157751f604d404";
    Map<String, String> headers = Map.of("host", "examplebucket.s3.amazonaws.com");
    assertThat(verify("GET", "/test.txt", query, headers, THEN.plusSeconds(86_000)).key()).isEqualTo(KEY);
    assertThatThrownBy(() -> verify("GET", "/test.txt", query, headers, THEN.plusSeconds(86_401))).hasMessageContaining("expiré");
    assertThatThrownBy(() -> verify("GET", "/test.txt", query.replace("86400", "604800"), headers, THEN)).isInstanceOf(Refused.class);
    assertThatThrownBy(() -> verify("GET", "/test.txt", query + "&versionId=x", headers, THEN)).isInstanceOf(Refused.class);
  }

  /** L'exemple d'envoi découpé : 65 536 puis 1 024 « a », chaque morceau signé. */
  @Test
  void checksEachSignedChunk() throws Exception {
    Map<String, String> headers = new HashMap<>(Map.of("host", "s3.amazonaws.com", "x-amz-date", "20130524T000000Z", "x-amz-storage-class", "REDUCED_REDUNDANCY", "x-amz-content-sha256", "STREAMING-AWS4-HMAC-SHA256-PAYLOAD",
        "content-encoding", "aws-chunked", "x-amz-decoded-content-length", "66560", "content-length", "66824",
        "authorization", "AWS4-HMAC-SHA256 Credential=" + CREDENTIAL + ",SignedHeaders=content-encoding;content-length;host;x-amz-content-sha256;x-amz-date;x-amz-decoded-content-length;x-amz-storage-class,Signature=4f232c4386841ef735655705268965c44a0e4690baa4adea153f7db9fa80a0a9"));
    Signature.Verified verified = verify("PUT", "/examplebucket/chunkObject.txt", null, headers, THEN);
    String good = "10000;chunk-signature=ad80c730a21e5b8d04586a2213dd63b9a0e99e0e2307b0ade35a65485a288648\r\n" + "a".repeat(65_536) + "\r\n400;chunk-signature=0055627c9e194cb4542bae2aa5492e3c1575bbb81b612b7d234b86a503ef5497\r\n" + "a".repeat(1024)
        + "\r\n0;chunk-signature=b6c6ea8a5354eaf15b3cb7646744f4275b71ea724fed81ceb9323e279d449df9\r\n\r\n";
    assertThat(read(good, verified, headers)).isEqualTo("a".repeat(66_560));
    // Un octet changé, un morceau retiré, la fin coupée : tout est refusé.
    assertThatThrownBy(() -> read(good.replaceFirst("aaaa\r\n400", "aaba\r\n400"), verified, headers)).isInstanceOf(Refused.class);
    assertThatThrownBy(() -> read(good.substring(good.indexOf("400;")), verified, headers)).isInstanceOf(Refused.class);
    for (int cut = 1; cut < good.length() - 2; cut += 997) { String part = good.substring(0, good.length() - 2 - cut); assertThatThrownBy(() -> read(part, verified, headers)).isInstanceOf(Refused.class); }
  }

  private static String read(String body, Signature.Verified verified, Map<String, String> headers) throws Exception {
    return new String(new Body(new ByteArrayInputStream(body.getBytes(StandardCharsets.US_ASCII)), verified, headers::get, null).readAllBytes(), StandardCharsets.US_ASCII);
  }

  @Test
  void readsRanges() {
    assertThat(S3.range("bytes=0-9", 100)).containsExactly(0, 9);
    assertThat(S3.range("bytes=90-", 100)).containsExactly(90, 99);
    assertThat(S3.range("bytes=-10", 100)).containsExactly(90, 99);
    assertThat(S3.range("bytes=-1000", 100)).containsExactly(0, 99);
    assertThat(S3.range("bytes=50-1000", 100)).containsExactly(50, 99);
    for (String odd : new String[] {"bytes=5-2", "bytes=-", "octets=1-2", "bytes=0-1,5-6", "bytes=a-b"}) assertThat(S3.range(odd, 100)).isNull();
    for (String far : new String[] {"bytes=100-", "bytes=-0", "bytes=200-300"}) assertThatThrownBy(() -> S3.range(far, 100)).isInstanceOf(Refused.class);
  }
}
