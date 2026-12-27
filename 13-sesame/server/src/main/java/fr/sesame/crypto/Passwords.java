package fr.sesame.crypto;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.Base64;
import java.util.Locale;
import java.util.concurrent.Semaphore;
import org.bouncycastle.crypto.generators.Argon2BytesGenerator;
import org.bouncycastle.crypto.params.Argon2Parameters;

/** Argon2id, avec les réglages conseillés par l'OWASP (19 Mio, 2 passages). */
public final class Passwords {
  private static final int MEMORY = 19 * 1024, PASSES = 2;
  /** Chaque calcul prend 19 Mio : au-delà d'un par cœur, ils se gênent et la mémoire déborde. */
  private static final Semaphore SLOTS = new Semaphore(Math.max(2, Runtime.getRuntime().availableProcessors()));
  private static final String NOBODY = hash("personne n'a ce mot de passe");

  private Passwords() {}

  /** Raison du refus, ou null. */
  public static String weakness(String password, String email) {
    if (password.length() < 10) return "Le mot de passe doit faire au moins 10 caractères.";
    if (password.length() > 200) return "Le mot de passe est trop long.";
    if (password.chars().distinct().count() < 5) return "Ce mot de passe est trop facile à deviner.";
    String lower = password.toLowerCase(Locale.ROOT), name = email.toLowerCase(Locale.ROOT).split("@")[0];
    if (name.length() >= 4 && lower.contains(name)) return "Le mot de passe ne doit pas contenir votre adresse.";
    return null;
  }

  public static String hash(String password) {
    byte[] salt = Crypto.random(16);
    var b64 = Base64.getEncoder().withoutPadding();
    return "$argon2id$v=19$m=%d,t=%d,p=1$%s$%s".formatted(MEMORY, PASSES, b64.encodeToString(salt), b64.encodeToString(derive(password, salt, MEMORY, PASSES)));
  }

  /** Sans compte ou sans mot de passe (null), calcule quand même : la durée ne dit pas si le compte existe. */
  public static boolean matches(String password, String stored) {
    String[] parts = (stored == null ? NOBODY : stored).split("\\$");
    String[] cost = parts[3].split("[=,]");
    byte[] expected = Base64.getDecoder().decode(parts[5]);
    boolean same = Crypto.same(expected, derive(password, Base64.getDecoder().decode(parts[4]), Integer.parseInt(cost[1]), Integer.parseInt(cost[3])));
    return same && stored != null;
  }

  private static byte[] derive(String password, byte[] salt, int memory, int passes) {
    var generator = new Argon2BytesGenerator();
    generator.init(new Argon2Parameters.Builder(Argon2Parameters.ARGON2_id).withVersion(Argon2Parameters.ARGON2_VERSION_13).withMemoryAsKB(memory).withIterations(passes).withParallelism(1).withSalt(salt).build());
    byte[] out = new byte[32];
    SLOTS.acquireUninterruptibly();
    try {
      // « é » s'écrit de deux façons selon les claviers : une seule est gardée.
      generator.generateBytes(Normalizer.normalize(password, Normalizer.Form.NFKC).getBytes(StandardCharsets.UTF_8), out);
    } finally {
      SLOTS.release();
    }
    return out;
  }
}
