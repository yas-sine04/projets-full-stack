package fr.sesame.webauthn;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Lecture du sous-ensemble de CBOR utilisé par WebAuthn : longueurs définies, ni étiquettes ni flottants. */
final class Cbor {
  private final ByteBuffer in;

  private Cbor(ByteBuffer in) { this.in = in; }

  /** Lit une valeur et avance dans le tampon jusqu'à ce qui la suit. */
  static Object read(ByteBuffer in) {
    try {
      return new Cbor(in).value(0);
    } catch (BufferUnderflowException e) {
      throw new IllegalArgumentException("CBOR coupé");
    }
  }

  @SuppressWarnings("unchecked")
  static Map<Object, Object> readMap(ByteBuffer in) {
    if (read(in) instanceof Map<?, ?> map) return (Map<Object, Object>) map;
    throw new IllegalArgumentException("CBOR : une table était attendue");
  }

  private Object value(int depth) {
    if (depth > 8) throw new IllegalArgumentException("CBOR trop profond");
    int head = in.get() & 255, major = head >> 5, extra = head & 31;
    if (major == 7) {
      return switch (extra) { case 20 -> false; case 21 -> true; case 22 -> NULL; default -> throw new IllegalArgumentException("CBOR : valeur non prise en charge"); };
    }
    long n = extra < 24 ? extra : switch (extra) {
      case 24 -> in.get() & 255L;
      case 25 -> in.getShort() & 65535L;
      case 26 -> in.getInt() & 0xffffffffL;
      case 27 -> in.getLong();
      default -> throw new IllegalArgumentException("CBOR : longueur indéfinie");
    };
    if (n < 0) throw new IllegalArgumentException("CBOR : nombre trop grand");
    return switch (major) {
      case 0 -> n;
      case 1 -> -1 - n;
      case 2 -> bytes(n);
      case 3 -> new String(bytes(n), StandardCharsets.UTF_8);
      case 4 -> { List<Object> list = new ArrayList<>(); for (long i = 0; i < count(n, 1); i++) list.add(value(depth + 1)); yield list; }
      case 5 -> {
        Map<Object, Object> map = new HashMap<>();
        for (long i = 0; i < count(n, 2); i++) if (map.put(value(depth + 1), value(depth + 1)) != null) throw new IllegalArgumentException("CBOR : clé répétée");
        yield map;
      }
      default -> throw new IllegalArgumentException("CBOR : étiquette");
    };
  }

  private static final Object NULL = new Object();

  /** La longueur annoncée est comparée à ce qui reste avant toute réservation de mémoire. */
  private byte[] bytes(long n) {
    byte[] b = new byte[(int) count(n, 1)];
    in.get(b);
    return b;
  }

  private long count(long n, int size) {
    if (n > 65536 || n * size > in.capacity()) throw new IllegalArgumentException("CBOR : longueur impossible");
    return n;
  }
}
