package fr.tournee.account;

import jakarta.enterprise.context.ApplicationScoped;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/** PBKDF2-HMAC-SHA256. L'empreinte contient son nombre d'itérations, qui peut donc augmenter plus tard. */
@ApplicationScoped
class Passwords {
  private static final SecureRandom RANDOM = new SecureRandom();
  private final int iterations;
  private final String decoy;

  Passwords(@ConfigProperty(name = "tournee.password-iterations") int iterations) {
    this.iterations = iterations;
    this.decoy = hash("leurre");
  }

  final String hash(String password) {
    byte[] salt = new byte[16];
    RANDOM.nextBytes(salt);
    var encoder = Base64.getEncoder();
    return iterations + "$" + encoder.encodeToString(salt) + "$" + encoder.encodeToString(derive(password, salt, iterations));
  }

  /** Avec une empreinte nulle (compte inconnu), fait le même travail puis refuse : la durée ne trahit rien. */
  boolean matches(String password, String hash) {
    var parts = (hash == null ? decoy : hash).split("\\$");
    var decoder = Base64.getDecoder();
    byte[] actual = derive(password, decoder.decode(parts[1]), Integer.parseInt(parts[0]));
    return MessageDigest.isEqual(actual, decoder.decode(parts[2])) && hash != null;
  }

  private static byte[] derive(String password, byte[] salt, int iterations) {
    try {
      var spec = new PBEKeySpec(password.toCharArray(), salt, iterations, 256);
      return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }
}
