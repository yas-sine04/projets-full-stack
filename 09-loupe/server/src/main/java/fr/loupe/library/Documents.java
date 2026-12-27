package fr.loupe.library;

import fr.loupe.ApiException;
import fr.loupe.Db;
import fr.loupe.extract.Type;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

/** Fichiers déposés et leur fiche. */
public class Documents {
  static final int PAGE = 50;
  private static final String COLUMNS = """
      d.id, d.collection_id, d.title, d.file_name, d.size, d.type, d.day, d.pages, d.note, d.added_at, a.name AS added_by,
      CASE WHEN d.status = 'READY' AND EXISTS (SELECT 1 FROM index_task t WHERE t.document_id = d.id) THEN 'INDEXING' ELSE d.status END AS state
      FROM document d LEFT JOIN account a ON a.id = d.added_by""";

  /** status : PENDING (à lire), INDEXING, READY ou FAILED. */
  public record Document(long id, long collectionId, String title, String fileName, long size, Type type, LocalDate day, int pages, String status, String note, OffsetDateTime addedAt, String addedBy) {}

  public record Page(List<Document> items, int total) {}

  public record Download(Path path, String fileName, Type type, long size) {}

  private final Db db;
  private final Path files;
  private final long maxBytes;
  private final Runnable added;

  /** added est appelé quand un fichier attend d'être lu. */
  public Documents(Db db, Path data, int maxMegabytes, Runnable added) throws IOException {
    this.db = db;
    this.files = Files.createDirectories(data.resolve("fichiers"));
    this.maxBytes = maxMegabytes * 1_000_000L;
    this.added = added;
    // Envois interrompus par un arrêt.
    try (var left = Files.newDirectoryStream(files, "envoi-*")) {
      for (var file : left) Files.delete(file);
    }
  }

  Path file(long id) {
    return files.resolve(Long.toString(id));
  }

  private static Document map(ResultSet r) throws SQLException {
    return new Document(r.getLong("id"), r.getLong("collection_id"), r.getString("title"), r.getString("file_name"), r.getLong("size"), Type.values()[r.getInt("type")], r.getObject("day", LocalDate.class), r.getInt("pages"),
        r.getString("state"), r.getString("note"), r.getObject("added_at", OffsetDateTime.class), r.getString("added_by"));
  }

  public Page list(long collection, long account, int page) {
    return db.tx(tx -> {
      Collections.require(tx, collection, account, Role.READER);
      return new Page(tx.query("SELECT " + COLUMNS + " WHERE d.collection_id = ? ORDER BY d.id DESC LIMIT ? OFFSET ?", Documents::map, collection, PAGE, (long) PAGE * Math.max(0, page - 1)),
          tx.one("SELECT count(*) FROM document WHERE collection_id = ?", r -> r.getInt(1), collection).orElseThrow());
    });
  }

  public Document get(long id, long account) {
    return db.tx(tx -> get(tx, id, account, Role.READER));
  }

  private static Document get(Db.Tx tx, long id, long account, Role wanted) throws SQLException {
    var document = tx.one("SELECT " + COLUMNS + " WHERE d.id = ?", Documents::map, id).orElseThrow(ApiException::notFound);
    Collections.require(tx, document.collectionId, account, wanted);
    return document;
  }

  public Document add(long collection, long account, String fileName, InputStream content) throws IOException {
    var name = fileName.replaceAll("^.*[/\\\\]|\\p{Cntrl}", "").strip();
    if (name.isEmpty() || name.length() > 255) throw ApiException.invalid("Nom de fichier invalide.");
    // Refuse avant de recevoir le fichier entier.
    db.tx(tx -> {
      Collections.require(tx, collection, account, Role.EDITOR);
      return null;
    });
    var temporary = Files.createTempFile(files, "envoi-", "");
    try {
      var digest = sha256();
      long size;
      try (var in = new DigestInputStream(content, digest); var out = Files.newOutputStream(temporary)) {
        size = 0;
        var buffer = new byte[1 << 16];
        for (int n = in.read(buffer); n >= 0; n = in.read(buffer)) {
          if ((size += n) > maxBytes) throw new ApiException(413, "TOO_LARGE", "Fichier trop gros : " + maxBytes / 1_000_000 + " Mo au plus.");
          out.write(buffer, 0, n);
        }
      }
      if (size == 0) throw ApiException.invalid("Ce fichier est vide.");
      long total = size;
      int dot = name.lastIndexOf('.');
      var title = (dot > 0 ? name.substring(0, dot) : name).replace('_', ' ').strip();
      var document = db.tx(tx -> {
        Collections.require(tx, collection, account, Role.EDITOR);
        var hash = digest.digest();
        var id = tx.one("INSERT INTO document (collection_id, title, file_name, size, sha256, added_by) VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT DO NOTHING RETURNING id", r -> r.getLong(1), collection, title, name, total, hash, account);
        if (id.isEmpty()) {
          var same = tx.one("SELECT title FROM document WHERE collection_id = ? AND sha256 = ?", r -> r.getString(1), collection, hash).orElse("");
          throw new ApiException(409, "DUPLICATE", "Ce fichier est déjà dans la collection : « " + same + " ».");
        }
        try {
          Files.move(temporary, file(id.get()), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
          throw new java.io.UncheckedIOException(e);
        }
        return get(tx, id.get(), account, Role.READER);
      });
      added.run();
      return document;
    } finally {
      Files.deleteIfExists(temporary);
    }
  }

  private static MessageDigest sha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  public Document edit(long id, long account, String title, LocalDate day) {
    if (title.isBlank() || title.length() > 300) throw ApiException.invalid("Donnez un titre de 300 caractères au plus.");
    if (day != null && (day.getYear() < 1000 || day.getYear() > 9999)) throw ApiException.invalid("Date invalide.");
    return db.tx(tx -> {
      get(tx, id, account, Role.EDITOR);
      tx.update("UPDATE document SET title = ?, day = ? WHERE id = ?", title.strip(), day, id);
      return get(tx, id, account, Role.EDITOR);
    });
  }

  public void delete(long id, long account) {
    db.tx(tx -> {
      get(tx, id, account, Role.EDITOR);
      return tx.update("DELETE FROM document WHERE id = ?", id);
    });
  }

  public void retry(long id, long account) {
    db.tx(tx -> {
      get(tx, id, account, Role.EDITOR);
      return tx.update("UPDATE document SET status = 'PENDING', attempts = 0, note = NULL WHERE id = ? AND status = 'FAILED'", id);
    });
    added.run();
  }

  public Download download(long id, long account) {
    var d = get(id, account);
    return new Download(file(id), d.fileName, d.type, d.size);
  }

  public String body(long id, long account) {
    return db.tx(tx -> {
      get(tx, id, account, Role.READER);
      return tx.one("SELECT body FROM document WHERE id = ?", r -> r.getString(1), id).orElseThrow(ApiException::notFound);
    });
  }

  /** Efface du disque les fichiers des documents supprimés. */
  public void eraseRemoved() throws IOException {
    for (long id : db.tx(tx -> tx.query("SELECT document_id FROM removed_file", r -> r.getLong(1)))) {
      Files.deleteIfExists(file(id));
      db.tx(tx -> tx.update("DELETE FROM removed_file WHERE document_id = ?", id));
    }
  }
}
