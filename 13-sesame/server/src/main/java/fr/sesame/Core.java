package fr.sesame;

import fr.sesame.crypto.Crypto.Vault;
import fr.sesame.oidc.SigningKeys;
import fr.sesame.webauthn.WebAuthn;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.jdbi.v3.core.Jdbi;

/** Ce que tout le serveur partage. */
public record Core(Jdbi db, Clock clock, Vault vault, URI address, SigningKeys keys, WebAuthn webauthn, boolean trustProxy) {
  static final List<Class<?>> ROWS = List.of(
    fr.sesame.account.Users.User.class, fr.sesame.account.Sessions.Session.class, fr.sesame.account.Tickets.Ticket.class, fr.sesame.account.Factors.Passkey.class, fr.sesame.account.Factors.Totp.class,
    fr.sesame.oidc.Clients.Client.class, fr.sesame.oidc.Requests.Request.class, fr.sesame.oidc.Grants.Grant.class, fr.sesame.oidc.Grants.Code.class, fr.sesame.oidc.Grants.Refresh.class,
    fr.sesame.oidc.Grants.Device.class, fr.sesame.oidc.Notices.Notice.class, fr.sesame.oidc.SigningKeys.Row.class);

  /** PostgreSQL garde les microsecondes : au-delà, une date relue ne serait plus égale à celle écrite. */
  public Instant now() { return clock.instant().truncatedTo(ChronoUnit.MICROS); }

  public boolean secure() { return "https".equals(address.getScheme()); }
}
