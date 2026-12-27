package fr.tournee.account;

import fr.tournee.ApiException;
import io.vertx.core.http.HttpServerRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import jakarta.ws.rs.CookieParam;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.core.NewCookie;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.config.inject.ConfigProperty;

@Path("/api")
class AccountResource {
  record Registration(
      @NotBlank(message = "Adresse e-mail invalide.") @Email(message = "Adresse e-mail invalide.") @Size(max = 254, message = "Adresse e-mail invalide.")
          String email,
      @NotNull @Size(min = 10, max = 200, message = "Le mot de passe doit contenir au moins 10 caractères.") String password) {}

  record Login(@NotNull @Size(max = 254) String email, @NotNull @Size(max = 200) String password) {}

  /** email est nul pour un visiteur. */
  record Session(String email) {}

  private final Accounts accounts;
  private final Sessions sessions;
  private final AttemptLimiter limiter;
  private final CurrentAccount account;
  private final boolean secure;

  AccountResource(Accounts accounts, Sessions sessions, AttemptLimiter limiter, CurrentAccount account,
      @ConfigProperty(name = "tournee.cookie-secure") boolean secure) {
    this.accounts = accounts;
    this.sessions = sessions;
    this.limiter = limiter;
    this.account = account;
    this.secure = secure;
  }

  @GET
  @Path("/session")
  public Session current() {
    return new Session(account.isPresent() ? account.email() : null);
  }

  @POST
  @Path("/accounts")
  public Response register(@Valid @NotNull Registration body, HttpServerRequest request) {
    limiter.check(request.remoteAddress().hostAddress());
    var email = body.email().strip();
    long id = accounts.createIfMissing(email, body.password())
        .orElseThrow(() -> new ApiException(409, "EMAIL_TAKEN", "Un compte existe déjà avec cette adresse."));
    return signedIn(201, id, email);
  }

  @POST
  @Path("/session")
  public Response login(@Valid @NotNull Login body, HttpServerRequest request) {
    limiter.check(request.remoteAddress().hostAddress());
    var found = accounts.authenticate(body.email().strip(), body.password())
        .orElseThrow(() -> new ApiException(401, "BAD_CREDENTIALS", "Adresse ou mot de passe incorrect."));
    return signedIn(200, found.id(), found.email());
  }

  @DELETE
  @Path("/session")
  public Response logout(@CookieParam(AccessFilter.COOKIE) String token) {
    if (token != null) sessions.close(token);
    return Response.noContent().cookie(cookie("", 0)).build();
  }

  private Response signedIn(int status, long id, String email) {
    return Response.status(status).entity(new Session(email)).cookie(cookie(sessions.open(id), Sessions.DAYS * 86_400)).build();
  }

  private NewCookie cookie(String value, int maxAge) {
    return new NewCookie.Builder(AccessFilter.COOKIE).value(value).path("/").maxAge(maxAge).httpOnly(true).secure(secure).sameSite(NewCookie.SameSite.LAX).build();
  }
}
