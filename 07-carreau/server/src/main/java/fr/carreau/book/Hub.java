package fr.carreau.book;

import fr.carreau.ApiException;
import fr.carreau.account.Accounts.Account;
import fr.carreau.book.Operation.Edit;
import fr.carreau.engine.Ref;
import fr.carreau.engine.Rewriter;
import fr.carreau.engine.Sheet;
import fr.carreau.engine.Structure;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Classeurs ouverts et personnes qui les regardent. Pour un même classeur, tout passe par un seul verrou : chacun
 * reçoit donc les changements dans le même ordre. Un classeur que plus personne ne regarde quitte la mémoire.
 */
public class Hub {
  private static final Logger LOG = LoggerFactory.getLogger(Hub.class);
  /** Toute la feuille : annuler une grande suppression doit rester possible. */
  static final int MAX_EDITS = Ref.ROWS * Ref.COLS;
  /** Au-delà, l'annulation dépasserait la taille d'un message ; elle n'est pas proposée. */
  private static final int MAX_UNDO_TEXT = 4_000_000;
  static final int MAX_INPUT = 2_000;

  /** Personne connectée à un classeur. send ne doit jamais bloquer. */
  public interface Client {
    void send(Object message);

    void close(String reason);
  }

  // Messages envoyés aux navigateurs. Une cellule est transmise en liste compacte : ligne, colonne, contenu, texte, type.

  record State(String type, long version, String title, Role role, String you, List<Object[]> cells, List<Person> people) {}

  record Change(String type, long version, Structure structure, List<Object[]> cells, String by) {}

  record Accepted(String type, UUID id, long version, Structure structure, List<Object[]> cells, UndoMessage undo) {}

  record UndoMessage(Structure structure, List<EditMessage> edits) {}

  /** Même forme que ce que le navigateur envoie : il n'a qu'à renvoyer l'annulation telle quelle. */
  public record EditMessage(int row, int col, String input, String expected, int shiftRows, int shiftCols) {}

  public record OperationMessage(UUID id, long base, Structure structure, List<EditMessage> edits) {}

  record Refused(String type, UUID id, String code, String message) {}

  record People(String type, List<Person> people) {}

  record Title(String type, String title) {}

  record Person(String key, String name, int row, int col) {}

  public final class Connection {
    private final long bookId;
    private final Account account;
    private final Role role;
    private final byte[] session;
    private final Client client;
    private final String key = UUID.randomUUID().toString();
    private int row;
    private int col;

    private Connection(long bookId, Account account, Role role, byte[] session, Client client) {
      this.bookId = bookId;
      this.account = account;
      this.role = role;
      this.session = session;
      this.client = client;
    }
  }

  private static final class Room {
    LiveBook book;
    final Set<Connection> connections = new LinkedHashSet<>();
    /** Vrai une fois retirée de la table : il faut alors en prendre une neuve. */
    boolean closed;
  }

  private final Books books;
  private final Map<Long, Room> rooms = new ConcurrentHashMap<>();

  public Hub(Books books) {
    this.books = books;
  }

  /** Exécute une action avec le classeur chargé, sans qu'une autre puisse s'intercaler. */
  private <T> T with(long bookId, Function<Room, T> action) {
    while (true) {
      var room = rooms.computeIfAbsent(bookId, id -> new Room());
      synchronized (room) {
        if (room.closed) continue;
        try {
          if (room.book == null) room.book = books.load(bookId);
          return action.apply(room);
        } finally {
          if (room.connections.isEmpty()) {
            room.closed = true;
            rooms.remove(bookId);
          }
        }
      }
    }
  }

  /** L'accès est vérifié à l'intérieur du verrou : un retrait simultané ne peut donc pas laisser une connexion ouverte. */
  public Connection connect(long bookId, Account account, byte[] session, Client client) {
    return with(bookId, room -> {
      var connection = new Connection(bookId, account, books.role(bookId, account.id()), session, client);
      room.connections.add(connection);
      client.send(new State("state", room.book.version(), books.titleOf(bookId), connection.role, connection.key, cells(room.book.sheet(), room.book.sheet().inputs().keySet()), people(room)));
      announcePeople(room);
      return connection;
    });
  }

  public void disconnect(Connection connection) {
    var room = rooms.get(connection.bookId);
    if (room == null) return;
    synchronized (room) {
      if (!room.connections.remove(connection)) return;
      if (room.connections.isEmpty()) {
        room.closed = true;
        rooms.remove(connection.bookId, room);
      } else {
        announcePeople(room);
      }
    }
  }

  public void moveCursor(Connection connection, int row, int col) {
    if (!Ref.inGrid(row, col)) return;
    with(connection.bookId, room -> {
      connection.row = row;
      connection.col = col;
      announcePeople(room);
      return null;
    });
  }

  public void submit(Connection connection, OperationMessage message) {
    try {
      if (!connection.role.edits()) throw new ApiException(403, "FORBIDDEN", "Vous pouvez seulement lire ce classeur.");
      var operation = read(message);
      with(connection.bookId, room -> {
        if (!room.connections.contains(connection)) return null; // accès retiré entre-temps
        apply(room, connection, operation, true);
        return null;
      });
    } catch (ApiException e) {
      connection.client.send(new Refused("refused", message.id(), e.code(), e.getMessage()));
    } catch (RuntimeException e) {
      LOG.error("Modification impossible dans le classeur {}", connection.bookId, e);
      connection.client.send(new Refused("refused", message.id(), "INTERNAL", "Le serveur n'a pas pu enregistrer votre modification. Réessayez."));
    }
  }

  private void apply(Room room, Connection author, Operation operation, boolean retry) {
    var known = books.alreadyApplied(author.bookId, operation.id());
    if (known.isPresent()) {
      // Renvoyée après une coupure : l'effet figure déjà dans l'état reçu à la reconnexion.
      author.client.send(new Accepted("accepted", operation.id(), room.book.version(), null, List.of(), null));
      return;
    }
    LiveBook.Applied applied;
    try {
      applied = room.book.apply(operation);
      if (!books.save(author.bookId, operation.id(), applied)) {
        reload(room, author.bookId);
        if (!retry) throw new ApiException(503, "BUSY", "Le classeur est très sollicité. Réessayez.");
        apply(room, author, operation, false);
        return;
      }
    } catch (ApiException e) {
      throw e;
    } catch (RuntimeException e) {
      // La mémoire peut être en avance sur la base : on repart de ce qui est enregistré.
      reload(room, author.bookId);
      throw e;
    }
    var cells = cells(room.book.sheet(), applied.changed());
    author.client.send(new Accepted("accepted", operation.id(), applied.version(), applied.structure(), cells, message(applied.undo())));
    var change = new Change("change", applied.version(), applied.structure(), cells, author.key);
    for (var connection : room.connections) if (connection != author) connection.client.send(change);
    if (applied.structure() != null) {
      for (var connection : room.connections) {
        var moved = applied.structure().move(new Ref(connection.row, connection.col));
        if (moved != null) {
          connection.row = moved.row();
          connection.col = moved.col();
        }
      }
      announcePeople(room);
    }
  }

  private void reload(Room room, long bookId) {
    room.book = books.load(bookId);
    for (var c : room.connections) {
      c.client.send(new State("state", room.book.version(), books.titleOf(bookId), c.role, c.key, cells(room.book.sheet(), room.book.sheet().inputs().keySet()), people(room)));
    }
  }

  private static Operation read(OperationMessage message) {
    if (message.id() == null) throw ApiException.invalid("Modification illisible.");
    var received = message.edits() == null ? List.<EditMessage>of() : message.edits();
    if (received.size() > MAX_EDITS) throw ApiException.invalid("Trop de cellules à la fois.");
    var edits = new ArrayList<Edit>(received.size());
    for (var e : received) {
      if (e == null || e.input() == null || !Ref.inGrid(e.row(), e.col())) throw ApiException.invalid("Modification hors de la feuille.");
      var input = Rewriter.shift(clean(e.input()), e.shiftRows(), e.shiftCols());
      if (input.length() > MAX_INPUT) throw ApiException.invalid("Une cellule contient au plus 2 000 caractères.");
      edits.add(new Edit(new Ref(e.row(), e.col()), input, e.expected()));
    }
    return new Operation(message.id(), message.base(), message.structure(), edits);
  }

  /** PostgreSQL refuse le caractère nul ; les espaces autour d'une saisie n'ont pas de sens. */
  private static String clean(String input) {
    return input.replace("\0", "").strip();
  }

  private static UndoMessage message(LiveBook.Undo undo) {
    if (undo.edits().stream().mapToLong(e -> e.input().length() + e.expected().length()).sum() > MAX_UNDO_TEXT) return null;
    return new UndoMessage(undo.structure(), undo.edits().stream().map(e -> new EditMessage(e.ref().row(), e.ref().col(), e.input(), e.expected(), 0, 0)).toList());
  }

  private static List<Object[]> cells(Sheet sheet, Collection<Ref> refs) {
    var cells = new ArrayList<Object[]>(refs.size());
    for (var ref : refs) {
      var view = sheet.view(ref);
      cells.add(new Object[] {ref.row(), ref.col(), view.input(), view.text(), view.kind().name()});
    }
    return cells;
  }

  private static List<Person> people(Room room) {
    return room.connections.stream().map(c -> new Person(c.key, c.account.name(), c.row, c.col)).toList();
  }

  private static void announcePeople(Room room) {
    var message = new People("people", people(room));
    room.connections.forEach(c -> c.client.send(message));
  }

  // Changements venus des pages, hors du direct

  public void renamed(long bookId, String title) {
    present(bookId).forEach(c -> c.client.send(new Title("title", title)));
  }

  public void removed(long bookId, Optional<Long> accountId) {
    present(bookId).stream().filter(c -> accountId.isEmpty() || accountId.get() == c.account.id()).forEach(c -> kick(c, "Vous n'avez plus accès à ce classeur."));
  }

  /** Ferme les onglets ouverts avec une session qui vient d'être fermée. */
  public void signedOut(byte[] session) {
    rooms.keySet().forEach(id -> present(id).stream().filter(c -> Arrays.equals(c.session, session)).forEach(c -> kick(c, "Vous êtes déconnecté.")));
  }

  private void kick(Connection connection, String reason) {
    disconnect(connection);
    connection.client.close(reason);
  }

  private List<Connection> present(long bookId) {
    var room = rooms.get(bookId);
    if (room == null) return List.of();
    synchronized (room) {
      return List.copyOf(room.connections);
    }
  }

  /** Valeurs affichées, pour l'export. */
  public String csv(long bookId) {
    return with(bookId, room -> Csv.write(room.book.sheet()));
  }
}
