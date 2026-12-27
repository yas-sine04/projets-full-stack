package fr.sesame.account;

import fr.sesame.Core;
import fr.sesame.crypto.Crypto;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.jdbi.v3.core.Handle;

/** Moyens de connexion autres que le mot de passe. */
public final class Factors {
  public record Passkey(UUID id, UUID userId, byte[] credential, byte[] publicKey, long signCount, boolean synced, String name, Instant createdAt, Instant usedAt) {}
  public record Totp(byte[] secret, boolean confirmed, long lastStep) {}

  private static final String LETTERS = "abcdefghjkmnpqrstuvwxyz23456789";

  private Factors() {}

  static List<Passkey> passkeys(Handle h, UUID user) { return h.createQuery("SELECT * FROM passkeys WHERE user_id = :user ORDER BY created_at").bind("user", user).mapTo(Passkey.class).list(); }

  static Optional<Totp> totp(Handle h, UUID user, boolean confirmed) {
    return h.createQuery("SELECT secret, confirmed, last_step FROM totp WHERE user_id = :user AND confirmed = :confirmed FOR UPDATE").bind("user", user).bind("confirmed", confirmed).mapTo(Totp.class).findOne();
  }

  /** Accepte un code du moment, une seule fois. */
  static boolean accept(Handle h, Core core, UUID user, Totp totp, String code) {
    long step = fr.sesame.crypto.Totp.match(core.vault().open(totp.secret, "totp " + user), code.replaceAll("\\s", ""), core.now(), totp.lastStep);
    if (step < 0) return false;
    h.createUpdate("UPDATE totp SET last_step = :step, confirmed = true WHERE user_id = :user").bind("step", step).bind("user", user).execute();
    return true;
  }

  static boolean useRecovery(Handle h, UUID user, String code) {
    return h.createUpdate("DELETE FROM recovery_codes WHERE user_id = :user AND hash = :hash").bind("user", user).bind("hash", Crypto.hash(clean(code))).execute() > 0;
  }

  static List<String> renewRecovery(Handle h, UUID user) {
    h.createUpdate("DELETE FROM recovery_codes WHERE user_id = :user").bind("user", user).execute();
    List<String> codes = new ArrayList<>();
    for (int i = 0; i < 10; i++) {
      var code = new StringBuilder();
      // Douze signes parmi 31 : près de 60 bits, hors de portée même si la base fuyait avec ses empreintes.
      for (int j = 0; j < 12; j++) { if (j == 4 || j == 8) code.append('-'); code.append(LETTERS.charAt(Crypto.below(LETTERS.length()))); }
      codes.add(code.toString());
      h.createUpdate("INSERT INTO recovery_codes (user_id, hash) VALUES (:user, :hash)").bind("user", user).bind("hash", Crypto.hash(clean(code.toString()))).execute();
    }
    return codes;
  }

  private static String clean(String code) { return code.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", ""); }

  static void removeTotp(Handle h, UUID user) {
    h.createUpdate("DELETE FROM totp WHERE user_id = :user").bind("user", user).execute();
    h.createUpdate("DELETE FROM recovery_codes WHERE user_id = :user").bind("user", user).execute();
  }
}
