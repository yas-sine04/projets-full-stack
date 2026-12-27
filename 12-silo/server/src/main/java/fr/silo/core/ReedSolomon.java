package fr.silo.core;

/**
 * Code de Reed-Solomon sur GF(256) : à partir de « data » morceaux, calcule « parity » morceaux de secours. N'importe
 * quels « data » morceaux parmi tous suffisent ensuite à retrouver les autres.
 */
public final class ReedSolomon {
  /** Table de multiplication du corps, de polynôme x⁸+x⁴+x³+x²+1. */
  private static final byte[][] MUL = new byte[256][256];
  private static final int[] INVERSE = new int[256];

  static {
    for (int a = 0; a < 256; a++) {
      for (int b = 0; b < 256; b++) {
        int product = 0;
        for (int x = a, y = b; y != 0; y >>= 1) {
          if ((y & 1) != 0) product ^= x;
          x <<= 1;
          if (x > 255) x ^= 0x11D;
        }
        MUL[a][b] = (byte) product;
        if (product == 1) INVERSE[a] = b;
      }
    }
  }

  public final int data;
  public final int parity;
  /** Matrice de Cauchy : toutes ses sous-matrices carrées sont inversibles, ce qui garantit la réparation. */
  private final int[][] rows;

  public ReedSolomon(int data, int parity) {
    if (data < 1 || parity < 1 || data + parity > 256) throw new IllegalArgumentException("Répartition impossible");
    this.data = data;
    this.parity = parity;
    rows = new int[parity][data];
    for (int i = 0; i < parity; i++) for (int j = 0; j < data; j++) rows[i][j] = INVERSE[(data + i) ^ j];
  }

  /** Remplit les morceaux de secours, rangés après les morceaux de données. */
  public void encode(byte[][] shards, int length) {
    for (int i = 0; i < parity; i++) combine(rows[i], shards, null, shards[data + i], length);
  }

  /** Recalcule les morceaux absents, dont les tableaux doivent exister. */
  public void repair(byte[][] shards, boolean[] present, int length) {
    int[] chosen = new int[data];
    int found = 0;
    for (int i = 0; i < data + parity && found < data; i++) if (present[i]) chosen[found++] = i;
    if (found < data) throw new IllegalArgumentException("Il manque trop de morceaux");
    int[][] inverse = null;
    for (int i = 0; i < data; i++) {
      if (present[i]) continue;
      if (inverse == null) inverse = invert(chosen);
      combine(inverse[i], shards, chosen, shards[i], length);
    }
    for (int i = 0; i < parity; i++) if (!present[data + i]) combine(rows[i], shards, null, shards[data + i], length);
  }

  /** out = somme des coefficient × morceau. */
  private static void combine(int[] factors, byte[][] shards, int[] which, byte[] out, int length) {
    boolean first = true;
    int j = 0;
    // Deux morceaux à la fois : moitié moins d'écritures en mémoire.
    for (; j + 1 < factors.length; j += 2) {
      byte[] ta = MUL[factors[j]], tb = MUL[factors[j + 1]];
      byte[] a = shards[which == null ? j : which[j]], b = shards[which == null ? j + 1 : which[j + 1]];
      if (first) for (int i = 0; i < length; i++) out[i] = (byte) (ta[a[i] & 255] ^ tb[b[i] & 255]);
      else for (int i = 0; i < length; i++) out[i] ^= (byte) (ta[a[i] & 255] ^ tb[b[i] & 255]);
      first = false;
    }
    if (j < factors.length) {
      byte[] ta = MUL[factors[j]], a = shards[which == null ? j : which[j]];
      if (first) for (int i = 0; i < length; i++) out[i] = ta[a[i] & 255];
      else for (int i = 0; i < length; i++) out[i] ^= ta[a[i] & 255];
    }
  }

  /** Pivot de Gauss sur les lignes des morceaux choisis. */
  private int[][] invert(int[] chosen) {
    int[][] m = new int[data][2 * data];
    for (int r = 0; r < data; r++) {
      if (chosen[r] < data) m[r][chosen[r]] = 1;
      else System.arraycopy(rows[chosen[r] - data], 0, m[r], 0, data);
      m[r][data + r] = 1;
    }
    for (int c = 0; c < data; c++) {
      int pivot = c;
      while (m[pivot][c] == 0) pivot++;
      int[] line = m[pivot];
      m[pivot] = m[c];
      m[c] = line;
      byte[] scale = MUL[INVERSE[line[c]]];
      for (int x = 0; x < 2 * data; x++) line[x] = scale[line[x]] & 255;
      for (int r = 0; r < data; r++) {
        if (r == c || m[r][c] == 0) continue;
        byte[] factor = MUL[m[r][c]];
        for (int x = 0; x < 2 * data; x++) m[r][x] ^= factor[line[x]] & 255;
      }
    }
    int[][] result = new int[data][];
    for (int r = 0; r < data; r++) result[r] = java.util.Arrays.copyOfRange(m[r], data, 2 * data);
    return result;
  }
}
