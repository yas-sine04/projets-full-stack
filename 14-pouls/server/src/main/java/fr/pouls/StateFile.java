package fr.pouls;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.function.UnaryOperator;

/** L'état, en mémoire et dans etat.json. Un changement est sur le disque avant d'être visible. */
public final class StateFile {
  public static final ObjectMapper JSON = JsonMapper.builder().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();
  private static final SecureRandom RANDOM = new SecureRandom();

  private final Path path;
  private volatile State state;

  public StateFile(Path folder) throws IOException {
    Files.createDirectories(folder);
    path = folder.resolve("etat.json");
    if (Files.exists(path)) state = JSON.readValue(path.toFile(), State.class);
    else update(s -> State.empty(random(32)));
  }

  public State get() { return state; }
  public boolean fresh() { return state.dashboards().isEmpty() && state.targets().isEmpty() && state.rules().isEmpty(); }

  public synchronized State update(UnaryOperator<State> change) {
    var next = change.apply(state);
    if (next.equals(state)) return state;
    try {
      var draft = path.resolveSibling("etat.json.brouillon");
      Files.deleteIfExists(draft);
      // Contient des secrets : lisible par le seul compte du serveur.
      Files.createFile(draft, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
      try (var out = FileChannel.open(draft, StandardOpenOption.WRITE)) {
        var bytes = ByteBuffer.wrap(JSON.writerWithDefaultPrettyPrinter().writeValueAsBytes(next));
        while (bytes.hasRemaining()) out.write(bytes);
        out.force(true);
      }
      Files.move(draft, path, StandardCopyOption.ATOMIC_MOVE);
      try (var folder = FileChannel.open(path.getParent())) { folder.force(true); }
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return state = next;
  }

  public static String random(int bytes) {
    var b = new byte[bytes];
    RANDOM.nextBytes(b);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
  }
}
