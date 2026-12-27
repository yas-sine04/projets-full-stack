package fr.pouls.intake;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import fr.pouls.store.Labels;
import fr.pouls.store.Store.Point;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

class IntakeTest {
  @Test void readsTheTextFormat() {
    var c = Exposition.parse("""
        # HELP requetes_total Requêtes\\nreçues
        # TYPE requetes_total counter
        requetes_total{route="/a\\"b\\\\c\\n",code="200",} 12
        requetes_total { code = "500" } 3e2 1700000000123

        temperature -Inf
        {"nom étrange",x="}"} NaN
        """, 5, false, Map.of("job", "j", "code", "externe"));
    assertThat(c.metas()).containsEntry("requetes_total", new Exposition.Meta("counter", "Requêtes\nreçues"));
    assertThat(c.points()).containsExactly(
        new Point(Labels.of("__name__", "requetes_total", "route", "/a\"b\\c\n", "code", "externe", "exported_code", "200", "job", "j"), 5, 12),
        new Point(Labels.of("__name__", "requetes_total", "code", "externe", "exported_code", "500", "job", "j"), 1700000000123L, 300),
        new Point(Labels.of("__name__", "temperature", "code", "externe", "job", "j"), 5, Double.NEGATIVE_INFINITY),
        new Point(Labels.of("__name__", "nom étrange", "x", "}", "code", "externe", "job", "j"), 5, Double.NaN));
    var open = Exposition.parse("# TYPE a counter\na_total 1 1700000000.5 # {trace=\"x\"} 0.4\n# EOF\nreste", 5, true, Map.of());
    assertThat(open.points()).containsExactly(new Point(Labels.of("__name__", "a_total"), 1700000000500L, 1));
    assertThat(open.metas()).containsKey("a_total");
    for (var bad : new String[] {"a{b=\"c} 1", "a{b=c} 1", "a", "a x", "a 1 2 3", "{b=\"c\"} 1", "a{b=\"1\",b=\"2\"} 1", "a 1d", "a{", "a{b", "a{b=", "a 1 1.5"}) assertThatThrownBy(() -> Exposition.parse("ok 1\n" + bad, 0, false, Map.of())).as(bad).isInstanceOf(Exposition.Unreadable.class).hasMessageStartingWith("Ligne 2");
  }

  private static byte[] field(int number, byte[] content) {
    var out = new ByteArrayOutputStream();
    out.write(number << 3 | 2);
    out.write(content.length); // moins de 128 dans ces tests
    out.writeBytes(content);
    return out.toByteArray();
  }
  private static byte[] join(byte[]... parts) { var out = new ByteArrayOutputStream(); for (var p : parts) out.writeBytes(p); return out.toByteArray(); }
  private static byte[] utf8(String s) { return s.getBytes(StandardCharsets.UTF_8); }

  @Test void readsRemoteWrite() {
    var label = field(1, join(field(1, utf8("__name__")), field(2, utf8("aaaaaaaaaaaaaaaaaaaa"))));
    var sample = field(2, join(new byte[] {1 << 3 | 1}, ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putDouble(4.5).array(), new byte[] {2 << 3, (byte) 0xe8, 7}));
    var message = join(field(1, join(label, sample)), field(3, utf8("ignoré")));
    // La suite de « a » est une copie qui se chevauche ; le reste est littéral.
    int run = new String(message, StandardCharsets.ISO_8859_1).indexOf("aaaaaaaa") + 1;
    var snappy = join(new byte[] {(byte) message.length, (byte) (run - 1 << 2)}, java.util.Arrays.copyOf(message, run), new byte[] {(byte) (18 << 2 | 2), 1, 0}, new byte[] {(byte) (message.length - run - 19 - 1 << 2)}, java.util.Arrays.copyOfRange(message, run + 19, message.length));
    assertThat(RemoteWrite.unpack(snappy)).isEqualTo(message);
    assertThat(RemoteWrite.read(snappy)).containsExactly(new Point(Labels.of("__name__", "aaaaaaaaaaaaaaaaaaaa"), 1000, 4.5));
    // N'importe quelle altération donne un refus propre ou un message lisible, jamais autre chose.
    var random = new Random(1);
    for (int i = 0; i < 20_000; i++) {
      var broken = java.util.Arrays.copyOf(snappy, random.nextInt(snappy.length + 1));
      for (int k = 0; k < 1 + random.nextInt(3) && broken.length > 0; k++) broken[random.nextInt(broken.length)] = (byte) random.nextInt();
      try { RemoteWrite.read(broken); } catch (RemoteWrite.Unreadable e) { /* attendu */ }
    }
  }
}
