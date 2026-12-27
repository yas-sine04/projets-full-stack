package fr.pouls.store;

import java.util.Arrays;

/** Des mesures dans l'ordre du temps (millisecondes). */
public final class Samples {
  /** « Cette série s'est arrêtée » : la valeur que Prometheus utilise pour le dire, un NaN bien particulier. */
  public static final long STALE_BITS = 0x7ff0000000000002L;
  public static final double STALE = Double.longBitsToDouble(STALE_BITS);

  public long[] t = new long[128];
  public double[] v = new double[128];
  public int size;

  public static boolean isStale(double value) { return value != value && Double.doubleToRawLongBits(value) == STALE_BITS; }

  /** Ce qui n'avance pas dans le temps est ignoré : un même passage peut être lu à deux endroits pendant un rangement. */
  public void add(long time, double value) {
    if (size > 0 && time <= t[size - 1]) return;
    if (size == t.length) { t = Arrays.copyOf(t, size * 2); v = Arrays.copyOf(v, size * 2); }
    t[size] = time;
    v[size++] = value;
  }
}
