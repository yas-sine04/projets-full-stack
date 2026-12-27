package fr.sesame;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.dropwizard.core.Configuration;
import io.dropwizard.db.DataSourceFactory;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.net.URI;

public class Settings extends Configuration {
  /** Adresse publique : c'est l'identité du service (« issuer ») et le domaine des clés d'accès. */
  @NotNull @JsonProperty public URI address;
  @NotNull @JsonProperty public String key;
  @JsonProperty public boolean trustProxy;
  @JsonProperty public boolean demo;
  @JsonProperty public String adminEmail = "";
  @JsonProperty public String adminPassword = "";
  @Valid @NotNull @JsonProperty public DataSourceFactory database = new DataSourceFactory();
}
