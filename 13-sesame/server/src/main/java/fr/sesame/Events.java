package fr.sesame;

import fr.sesame.web.Caller;
import java.util.UUID;
import org.jdbi.v3.core.Handle;

/** Journal de ce qui touche à la sécurité, montré à la personne concernée et aux administrateurs. */
public final class Events {
  public enum Kind {
    LOGIN, LOGIN_FAILED, LOGOUT, SESSION_ENDED, PASSWORD_CHANGED, PASSKEY_ADDED, PASSKEY_REMOVED, TOTP_ON, TOTP_OFF, RECOVERY_USED, RECOVERY_RENEWED,
    APP_ALLOWED, APP_REVOKED, TOKEN_REPLAYED, LINK_CREATED, LINK_USED, USER_CREATED, USER_CHANGED, USER_DELETED, FACTORS_RESET, GROUP_CHANGED, CLIENT_CREATED, CLIENT_CHANGED, CLIENT_DELETED, SECRET_RENEWED, KEYS_RENEWED
  }

  private Events() {}

  public static void add(Handle h, Core core, Kind kind, UUID user, UUID actor, String client, Caller from, String detail) {
    h.createUpdate("INSERT INTO events (at, kind, user_id, actor_id, client_id, ip, agent, detail) VALUES (:at, :kind, :user, :actor, :client, :ip, :agent, :detail)")
      .bind("at", core.now()).bind("kind", kind.name()).bind("user", user).bind("actor", actor != null && actor.equals(user) ? null : actor).bind("client", client)
      .bind("ip", from == null ? null : from.ip()).bind("agent", from == null ? null : from.agent()).bind("detail", detail).execute();
  }
}
