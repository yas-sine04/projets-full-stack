package fr.sesame;

import fr.sesame.account.AccountResource;
import fr.sesame.account.AdminResource;
import fr.sesame.account.LoginResource;
import fr.sesame.account.Users;
import fr.sesame.crypto.Crypto.Vault;
import fr.sesame.oidc.AuthorizeResource;
import fr.sesame.oidc.DiscoveryResource;
import fr.sesame.oidc.Notices;
import fr.sesame.oidc.RequestResource;
import fr.sesame.oidc.SigningKeys;
import fr.sesame.oidc.TokenResource;
import fr.sesame.web.Filters;
import fr.sesame.web.PagesResource;
import fr.sesame.web.Problem;
import fr.sesame.webauthn.WebAuthn;
import io.dropwizard.configuration.EnvironmentVariableSubstitutor;
import io.dropwizard.configuration.ResourceConfigurationSourceProvider;
import io.dropwizard.configuration.SubstitutingSourceProvider;
import io.dropwizard.core.Application;
import io.dropwizard.core.setup.Bootstrap;
import io.dropwizard.core.setup.Environment;
import io.dropwizard.lifecycle.Managed;
import java.net.URI;
import java.sql.Types;
import java.time.Clock;
import java.util.Base64;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.argument.AbstractArgumentFactory;
import org.jdbi.v3.core.argument.Argument;
import org.jdbi.v3.core.config.ConfigRegistry;
import org.jdbi.v3.core.mapper.reflect.ConstructorMapper;

public class App extends Application<Settings> {
  private final Clock clock;
  private Core core;

  public App(Clock clock) { this.clock = clock; }

  @Override
  public String getName() { return "sesame"; }

  public Core core() { return core; }

  @Override
  public void initialize(Bootstrap<Settings> bootstrap) {
    bootstrap.setConfigurationSourceProvider(new SubstitutingSourceProvider(new ResourceConfigurationSourceProvider(), new EnvironmentVariableSubstitutor(true, false)));
  }

  @Override
  public void run(Settings settings, Environment environment) {
    URI address = check(settings.address);
    var source = settings.database.build(environment.metrics(), "postgresql");
    environment.lifecycle().manage(source);
    Flyway.configure().dataSource(source).load().migrate();
    Jdbi db = Jdbi.create(source);
    // Par défaut, JDBI annonce un UUID absent comme du texte, ce que PostgreSQL refuse.
    db.registerArgument(new AbstractArgumentFactory<UUID>(Types.OTHER) {
      @Override protected Argument build(UUID value, ConfigRegistry config) { return (position, statement, context) -> statement.setObject(position, value); }
    });
    db.registerArrayType(String.class, "text");
    db.registerArrayType(UUID.class, "uuid");
    for (Class<?> c : Core.ROWS) db.registerRowMapper(ConstructorMapper.factory(c));
    Vault vault = new Vault(decode(settings.key));
    core = new Core(db, clock, vault, address, new SigningKeys(db, clock, vault), new WebAuthn(address), settings.trustProxy);
    core.keys().ensure();
    Users.firstAdmin(core, settings.adminEmail, settings.adminPassword);
    if (settings.demo) Demo.fill(core);

    var jersey = environment.jersey();
    for (Object o : new Object[] {new Filters(core), new Problem.Mapper(), new Problem.OAuthMapper(), new LoginResource(core), new AccountResource(core), new AdminResource(core),
        new AuthorizeResource(core), new RequestResource(core), new TokenResource(core), new DiscoveryResource(core), new PagesResource(core)}) jersey.register(o);

    var worker = environment.lifecycle().scheduledExecutorService("entretien").threads(2).build();
    Notices notices = new Notices(core);
    environment.lifecycle().manage(new Managed() {
      @Override public void start() {
        worker.scheduleWithFixedDelay(notices::sendQuietly, 1, 1, TimeUnit.SECONDS);
        worker.scheduleWithFixedDelay(new Housekeeping(core)::runQuietly, 1, 300, TimeUnit.SECONDS);
      }
      @Override public void stop() { notices.close(); }
    });
  }

  private static URI check(URI a) {
    boolean local = "localhost".equals(a.getHost());
    if (a.getHost() == null || !("https".equals(a.getScheme()) || local && "http".equals(a.getScheme())) || !a.getRawPath().isEmpty() || a.getQuery() != null)
      throw new IllegalArgumentException("SESAME_URL doit ressembler à https://connexion.exemple.fr, sans barre finale. Seul localhost peut se passer de https.");
    return a;
  }

  private static byte[] decode(String key) {
    try {
      return Base64.getDecoder().decode(key);
    } catch (IllegalArgumentException e) {
      return new byte[0];
    }
  }
}
