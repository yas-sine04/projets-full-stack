package fr.silo.core;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Random;
import org.junit.jupiter.api.Test;

class ReedSolomonTest {
  /** Toutes les pertes possibles, pour toutes les répartitions jusqu'à neuf disques. */
  @Test
  void survivesEveryLossItPromises() {
    Random random = new Random(1);
    for (int total = 3; total <= 9; total++) {
      for (int parity = 1; parity < total; parity++) {
        ReedSolomon code = new ReedSolomon(total - parity, parity);
        byte[][] shards = new byte[total][37];
        for (int i = 0; i < code.data; i++) random.nextBytes(shards[i]);
        code.encode(shards, 37);
        for (int kept = 0; kept < 1 << total; kept++) {
          if (Integer.bitCount(kept) < code.data) continue;
          byte[][] damaged = new byte[total][];
          boolean[] present = new boolean[total];
          for (int i = 0; i < total; i++) {
            present[i] = (kept >> i & 1) != 0;
            damaged[i] = present[i] ? shards[i].clone() : new byte[37];
            if (!present[i]) Arrays.fill(damaged[i], (byte) 0x55);
          }
          code.repair(damaged, present, 37);
          assertThat(Arrays.deepEquals(damaged, shards)).as("%d+%d, restent %s", code.data, parity, Integer.toBinaryString(kept)).isTrue();
        }
      }
    }
  }

  @Test
  void computesTheKnownChecksums() {
    byte[] text = "123456789".getBytes(StandardCharsets.US_ASCII);
    String[][] expected = {{"CRC32", "cbf43926"}, {"CRC32C", "e3069283"}, {"CRC64NVME", "ae8b14860a799888"}};
    for (String[] e : expected) {
      var sum = Checksums.of(e[0]);
      sum.update(text, 9);
      assertThat(HexFormat.of().formatHex(sum.value())).isEqualTo(e[1]);
    }
  }

  @Test
  void joinsChecksumsWithoutReadingAgain() {
    Random random = new Random(2);
    for (String algorithm : new String[] {"CRC32", "CRC32C", "CRC64NVME"}) {
      for (int n = 0; n < 200; n++) {
        byte[] a = new byte[random.nextInt(50)], b = new byte[random.nextInt(5000)], all = new byte[a.length + b.length];
        random.nextBytes(a);
        random.nextBytes(b);
        System.arraycopy(a, 0, all, 0, a.length);
        System.arraycopy(b, 0, all, a.length, b.length);
        assertThat(Checksums.join(algorithm, value(algorithm, a), value(algorithm, b), b.length)).isEqualTo(value(algorithm, all));
      }
    }
  }

  private static byte[] value(String algorithm, byte[] bytes) {
    var sum = Checksums.of(algorithm);
    sum.update(bytes, bytes.length);
    return sum.value();
  }
}
