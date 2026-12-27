package fr.pouls.intake;

import fr.pouls.store.Labels;
import fr.pouls.store.Store.Point;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

/**
 * Ce que Prometheus, l'agent Grafana ou OpenTelemetry envoient par « remote write » (version 1) : un message protobuf
 * compressé avec Snappy. Les deux formats sont courts, ils sont lus ici directement.
 */
public final class RemoteWrite {
  private static final int LIMIT = 64 << 20;

  public static final class Unreadable extends RuntimeException {
    Unreadable(String message) { super(message, null, false, false); }
  }

  public static List<Point> read(byte[] compressed) {
    try {
      return message(unpack(compressed));
    } catch (IndexOutOfBoundsException | NegativeArraySizeException e) {
      throw new Unreadable("Message tronqué ou abîmé.");
    }
  }

  /** Snappy : des morceaux littéraux, et des copies de ce qui vient d'être écrit. */
  static byte[] unpack(byte[] in) {
    int length = 0, at = 0;
    for (int shift = 0; ; shift += 7) {
      int b = in[at++];
      length |= (b & 0x7f) << shift;
      if (b >= 0) break;
      if (shift > 28) throw new Unreadable("Longueur illisible.");
    }
    if (length < 0 || length > LIMIT) throw new Unreadable("Message trop gros.");
    var out = new byte[length];
    int n = 0;
    while (at < in.length) {
      int tag = in[at++] & 0xff, size, back;
      if ((tag & 3) == 0) {
        size = (tag >> 2) + 1;
        if (size > 60) { int bytes = size - 60; size = 0; for (int i = 0; i < bytes; i++) size |= (in[at++] & 0xff) << 8 * i; size++; }
        System.arraycopy(in, at, out, n, size);
        at += size;
        n += size;
        continue;
      }
      if ((tag & 3) == 1) {
        size = (tag >> 2 & 7) + 4;
        back = (tag >> 5) << 8 | in[at++] & 0xff;
      } else {
        size = (tag >> 2) + 1;
        back = in[at++] & 0xff | (in[at++] & 0xff) << 8;
        if ((tag & 3) == 3) back |= (in[at++] & 0xff) << 16 | (in[at++] & 0xff) << 24;
      }
      if (back <= 0 || back > n) throw new Unreadable("Copie hors du message.");
      // Octet par octet : une copie peut se chevaucher elle-même.
      for (int i = 0; i < size; i++, n++) out[n] = out[n - back];
    }
    if (n != length) throw new Unreadable("Message incomplet.");
    return out;
  }

  private static final class Reader {
    final byte[] data;
    int at;
    final int end;
    Reader(byte[] data, int at, int end) { this.data = data; this.at = at; this.end = end; if (at < 0 || end > data.length || end < at) throw new IndexOutOfBoundsException(); }
    boolean more() { return at < end; }
    long var() {
      long n = 0;
      for (int shift = 0; shift < 70; shift += 7) { byte b = data[at++]; n |= (b & 0x7fL) << shift; if (b >= 0) return n; }
      throw new IndexOutOfBoundsException();
    }
    long fixed64() { long n = 0; for (int i = 0; i < 8; i++) n |= (data[at++] & 0xffL) << 8 * i; return n; }
    Reader part() { int size = (int) var(); var r = new Reader(data, at, at + size); at += size; return r; }
    String text() { var r = part(); return new String(data, r.at, r.end - r.at, StandardCharsets.UTF_8); }
    void skip(long tag) {
      switch ((int) (tag & 7)) { case 0 -> var(); case 1 -> at += 8; case 2 -> part(); case 5 -> at += 4; default -> throw new Unreadable("Champ inconnu."); }
    }
  }

  private static List<Point> message(byte[] data) {
    var out = new ArrayList<Point>();
    var in = new Reader(data, 0, data.length);
    while (in.more()) {
      long tag = in.var();
      if (tag != (1 << 3 | 2)) { in.skip(tag); continue; }
      var series = in.part();
      var names = new TreeMap<String, String>();
      var times = new ArrayList<Long>(1);
      var values = new ArrayList<Double>(1);
      while (series.more()) {
        long field = series.var();
        if (field == (1 << 3 | 2)) {
          var label = series.part();
          String name = "", value = "";
          while (label.more()) { long f = label.var(); if (f == (1 << 3 | 2)) name = label.text(); else if (f == (2 << 3 | 2)) value = label.text(); else label.skip(f); }
          names.put(name, value);
        } else if (field == (2 << 3 | 2)) {
          var sample = series.part();
          double value = 0;
          long time = 0;
          while (sample.more()) { long f = sample.var(); if (f == (1 << 3 | 1)) value = Double.longBitsToDouble(sample.fixed64()); else if (f == (2 << 3)) time = sample.var(); else sample.skip(f); }
          times.add(time);
          values.add(value);
        } else series.skip(field);
      }
      if (names.getOrDefault(Labels.NAME, "").isEmpty()) throw new Unreadable("Une série n'a pas de nom.");
      var labels = Labels.of(names);
      for (int i = 0; i < times.size(); i++) out.add(new Point(labels, times.get(i), values.get(i)));
    }
    return out;
  }

  private RemoteWrite() {}
}
