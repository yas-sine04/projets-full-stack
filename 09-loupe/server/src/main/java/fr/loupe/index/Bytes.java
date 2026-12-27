package fr.loupe.index;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/** Lecture d'entiers à taille variable : 7 bits par octet, le huitième annonce une suite. */
final class Bytes {
  private final ByteBuffer buffer;
  private int at;

  Bytes(ByteBuffer buffer, int at) {
    this.buffer = buffer;
    this.at = at;
  }

  int number() {
    int result = 0;
    for (int shift = 0; ; shift += 7) {
      byte b = buffer.get(at++);
      result |= (b & 0x7f) << shift;
      if (b >= 0) return result;
    }
  }

  long wide() {
    long value = buffer.getLong(at);
    at += 8;
    return value;
  }

  String text() {
    var bytes = new byte[number()];
    buffer.get(at, bytes);
    at += bytes.length;
    return new String(bytes, StandardCharsets.UTF_8);
  }
}
