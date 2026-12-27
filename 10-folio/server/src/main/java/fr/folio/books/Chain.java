package fr.folio.books;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * Empreinte d'une écriture validée. Elle inclut celle de l'écriture précédente : changer, retirer ou intercaler une
 * écriture, même directement dans la base, change toutes les empreintes qui suivent.
 */
public final class Chain {
  public record Line(String account, String label, long debit, long credit) {}

  public record Entry(int number, String journal, LocalDate day, String piece, String label, Instant postedAt, Long reverses, boolean opening, List<Line> lines) {}

  private Chain() {}

  public static byte[] start() {
    return new byte[32];
  }

  public static byte[] next(byte[] previous, Entry e) {
    var bytes = new ByteArrayOutputStream();
    // writeUTF note la longueur de chaque texte : deux contenus différents ne peuvent pas donner la même suite d'octets.
    try (var out = new DataOutputStream(bytes)) {
      out.write(previous);
      out.writeInt(e.number);
      out.writeUTF(e.journal);
      out.writeLong(e.day.toEpochDay());
      out.writeUTF(e.piece);
      out.writeUTF(e.label);
      out.writeLong(e.postedAt.getEpochSecond());
      out.writeLong(e.reverses == null ? 0 : e.reverses);
      out.writeBoolean(e.opening);
      out.writeInt(e.lines.size());
      for (var l : e.lines) {
        out.writeUTF(l.account);
        out.writeUTF(l.label);
        out.writeLong(l.debit);
        out.writeLong(l.credit);
      }
      return MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray());
    } catch (IOException x) {
      throw new UncheckedIOException(x);
    } catch (NoSuchAlgorithmException x) {
      throw new IllegalStateException(x);
    }
  }
}
