package fr.carreau.book;

import fr.carreau.ApiException;
import fr.carreau.Db;
import fr.carreau.Tokens;
import fr.carreau.engine.Ref;
import fr.carreau.engine.Structure;
import fr.carreau.engine.Structure.Axis;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;

/** Classeurs, membres et liens de partage dans la base. */
public class Books {
  public record Summary(long id, String title, Role role, String updatedAt) {}

  public record Member(long id, String name, String email, Role role) {}

  private final Db db;

  public Books(Db db) {
    this.db = db;
  }

  public List<Summary> list(long accountId) {
    return db.tx(tx -> tx.query("SELECT b.id, b.title, m.role, b.updated_at FROM member m JOIN book b ON b.id = m.book_id WHERE m.account_id = ? ORDER BY b.updated_at DESC, b.id DESC",
        r -> new Summary(r.getLong(1), r.getString(2), Role.valueOf(r.getString(3)), r.getObject(4, OffsetDateTime.class).toInstant().toString()), accountId));
  }

  public long create(long accountId, String title, Map<Ref, String> inputs) {
    return db.tx(tx -> {
      long id = tx.one("INSERT INTO book (title) VALUES (?) RETURNING id", r -> r.getLong(1), title(title)).orElseThrow();
      tx.update("INSERT INTO member VALUES (?, ?, 'OWNER')", id, accountId);
      insert(tx, id, inputs);
      return id;
    });
  }

  public Role role(long bookId, long accountId) {
    return db.tx(tx -> tx.one("SELECT role FROM member WHERE book_id = ? AND account_id = ?", r -> Role.valueOf(r.getString(1)), bookId, accountId)).orElseThrow(ApiException::notFound);
  }

  void require(long bookId, long accountId, Role minimum) {
    if (role(bookId, accountId).compareTo(minimum) > 0) throw new ApiException(403, "FORBIDDEN", "Vous n'avez pas le droit de faire cela dans ce classeur.");
  }

  String titleOf(long bookId) {
    return db.tx(tx -> tx.one("SELECT title FROM book WHERE id = ?", r -> r.getString(1), bookId)).orElseThrow(ApiException::notFound);
  }

  public String rename(long bookId, long accountId, String title) {
    require(bookId, accountId, Role.EDITOR);
    db.tx(tx -> tx.update("UPDATE book SET title = ? WHERE id = ?", title(title), bookId));
    return title(title);
  }

  public void delete(long bookId, long accountId) {
    require(bookId, accountId, Role.OWNER);
    db.tx(tx -> tx.update("DELETE FROM book WHERE id = ?", bookId));
  }

  private static String title(String title) {
    if (title.isBlank() || title.length() > 100) throw ApiException.invalid("Donnez un titre de 100 caractères au plus.");
    return title.strip();
  }

  // Partage

  public List<Member> members(long bookId, long accountId) {
    require(bookId, accountId, Role.OWNER);
    return db.tx(tx -> tx.query("SELECT a.id, a.name, a.email, m.role FROM member m JOIN account a ON a.id = m.account_id WHERE m.book_id = ? ORDER BY m.role = 'OWNER' DESC, lower(a.name), a.id",
        r -> new Member(r.getLong(1), r.getString(2), r.getString(3), Role.valueOf(r.getString(4))), bookId));
  }

  public String share(long bookId, long accountId, Role role) {
    require(bookId, accountId, Role.OWNER);
    if (role == Role.OWNER) throw ApiException.invalid("Choisissez la modification ou la lecture.");
    var token = Tokens.create();
    db.tx(tx -> tx.update("INSERT INTO link VALUES (?, ?, ?) ON CONFLICT (book_id, role) DO UPDATE SET token_hash = EXCLUDED.token_hash", bookId, role.name(), Tokens.hash(token)));
    return token;
  }

  /** Ouvre l'accès au titulaire du lien. Un lien moins généreux n'enlève jamais un droit déjà acquis. */
  public long join(String token, long accountId) {
    return db.tx(tx -> {
      record Link(long bookId, String role) {}
      var link = tx.one("SELECT book_id, role FROM link WHERE token_hash = ?", r -> new Link(r.getLong(1), r.getString(2)), Tokens.hash(token))
          .orElseThrow(() -> new ApiException(404, "BAD_LINK", "Ce lien de partage est incomplet, ou il a été remplacé."));
      tx.update("INSERT INTO member VALUES (?, ?, ?) ON CONFLICT (book_id, account_id) DO UPDATE SET role = 'EDITOR' WHERE member.role = 'VIEWER' AND EXCLUDED.role = 'EDITOR'", link.bookId(), accountId, link.role());
      return link.bookId();
    });
  }

  /** Retire un membre. Les liens sont annulés aussi : sinon, le même lien lui rouvrirait la porte. */
  public void removeMember(long bookId, long accountId, long memberId) {
    if (accountId != memberId) require(bookId, accountId, Role.OWNER);
    else if (role(bookId, accountId) == Role.OWNER) throw ApiException.invalid("Vous êtes propriétaire de ce classeur : vous pouvez le supprimer, pas le quitter.");
    db.tx(tx -> {
      if (tx.update("DELETE FROM member WHERE book_id = ? AND account_id = ?", bookId, memberId) == 0) throw ApiException.notFound();
      return accountId == memberId ? 0 : tx.update("DELETE FROM link WHERE book_id = ?", bookId);
    });
  }

  // Contenu

  LiveBook load(long bookId) {
    return db.tx(tx -> {
      // Le verrou partagé attend une écriture en cours : version et cellules sont lues dans le même état.
      long version = tx.one("SELECT version FROM book WHERE id = ? FOR SHARE", r -> r.getLong(1), bookId).orElseThrow(ApiException::notFound);
      var inputs = new LinkedHashMap<Ref, String>();
      tx.query("SELECT \"row\", col, input FROM cell WHERE book_id = ?", r -> inputs.put(new Ref(r.getInt(1), r.getInt(2)), r.getString(3)), bookId);
      var structures = new TreeMap<Long, Structure>();
      tx.query("SELECT version, axis, inserted, position, amount FROM operation WHERE book_id = ? AND axis IS NOT NULL",
          r -> structures.put(r.getLong(1), new Structure(Axis.valueOf(r.getString(2)), r.getBoolean(3), r.getInt(4), r.getInt(5))), bookId);
      return new LiveBook(version, inputs, structures);
    });
  }

  Optional<Long> alreadyApplied(long bookId, UUID operationId) {
    return db.tx(tx -> tx.one("SELECT version FROM operation WHERE book_id = ? AND op_id = ?", r -> r.getLong(1), bookId, operationId));
  }

  /** Enregistre l'effet d'une modification. Renvoie false si un autre serveur a modifié le classeur entre-temps. */
  boolean save(long bookId, UUID operationId, LiveBook.Applied applied) {
    return db.tx(tx -> {
      if (tx.update("UPDATE book SET version = ?, updated_at = now() WHERE id = ? AND version = ?", applied.version(), bookId, applied.version() - 1) == 0) return false;
      var s = applied.structure();
      if (s == null) {
        tx.update("INSERT INTO operation (book_id, version, op_id) VALUES (?, ?, ?)", bookId, applied.version(), operationId);
        var deleted = new ArrayList<Ref>();
        var written = new LinkedHashMap<Ref, String>();
        applied.inputs().forEach((ref, input) -> {
          if (input.isEmpty()) deleted.add(ref);
          else written.put(ref, input);
        });
        delete(tx, bookId, deleted);
        insert(tx, bookId, written);
      } else {
        tx.update("INSERT INTO operation (book_id, version, op_id, axis, inserted, position, amount) VALUES (?, ?, ?, ?, ?, ?, ?)",
            bookId, applied.version(), operationId, s.axis().name(), s.insert(), s.index(), s.count());
        tx.update("DELETE FROM cell WHERE book_id = ?", bookId);
        insert(tx, bookId, applied.inputs());
      }
      return true;
    });
  }

  /** Une seule commande avec des tableaux : bien plus rapide que des lots quand toute la feuille change. */
  private static void insert(Db.Tx tx, long bookId, Map<Ref, String> inputs) throws SQLException {
    if (inputs.isEmpty()) return;
    var cells = List.copyOf(inputs.entrySet());
    tx.update("""
        INSERT INTO cell (book_id, "row", col, input) SELECT ?, r, c, i FROM unnest(?::int[], ?::int[], ?::text[]) AS t (r, c, i)
        ON CONFLICT (book_id, "row", col) DO UPDATE SET input = EXCLUDED.input""",
        bookId, rows(cells.stream().map(Map.Entry::getKey).toList()), cols(cells.stream().map(Map.Entry::getKey).toList()), cells.stream().map(Map.Entry::getValue).toArray(String[]::new));
  }

  private static void delete(Db.Tx tx, long bookId, List<Ref> refs) throws SQLException {
    if (refs.isEmpty()) return;
    tx.update("DELETE FROM cell USING unnest(?::int[], ?::int[]) AS t (r, c) WHERE book_id = ? AND \"row\" = r AND col = c", rows(refs), cols(refs), bookId);
  }

  private static int[] rows(List<Ref> refs) {
    return refs.stream().mapToInt(Ref::row).toArray();
  }

  private static int[] cols(List<Ref> refs) {
    return refs.stream().mapToInt(Ref::col).toArray();
  }

  /** Les insertions et suppressions sont gardées ; le reste du journal ne sert qu'aux renvois après une coupure. */
  public void purgeJournal() {
    db.tx(tx -> tx.update("DELETE FROM operation WHERE axis IS NULL AND applied_at < now() - interval '2 days'"));
  }
}
