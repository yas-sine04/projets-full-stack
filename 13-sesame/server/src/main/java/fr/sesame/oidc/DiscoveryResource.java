package fr.sesame.oidc;

import fr.sesame.Core;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Où est quoi : les applications se règlent toutes seules à partir de là. */
@Path("/.well-known")
@Produces(MediaType.APPLICATION_JSON)
public final class DiscoveryResource {
  private final Core core;

  public DiscoveryResource(Core core) { this.core = core; }

  @GET @Path("openid-configuration")
  public Response discovery() {
    String a = core.address().toString();
    Map<String, Object> d = new LinkedHashMap<>();
    d.put("issuer", a);
    d.put("authorization_endpoint", a + "/oauth/authorize");
    d.put("token_endpoint", a + "/oauth/token");
    d.put("userinfo_endpoint", a + "/oauth/userinfo");
    d.put("jwks_uri", a + "/oauth/keys");
    d.put("revocation_endpoint", a + "/oauth/revoke");
    d.put("introspection_endpoint", a + "/oauth/introspect");
    d.put("device_authorization_endpoint", a + "/oauth/device");
    d.put("end_session_endpoint", a + "/oauth/logout");
    d.put("scopes_supported", Scopes.ALL);
    d.put("response_types_supported", List.of("code"));
    d.put("response_modes_supported", List.of("query"));
    d.put("grant_types_supported", List.of("authorization_code", "refresh_token", "client_credentials", TokenResource.DEVICE));
    d.put("subject_types_supported", List.of("public"));
    d.put("id_token_signing_alg_values_supported", List.of("RS256"));
    d.put("token_endpoint_auth_methods_supported", List.of("client_secret_basic", "client_secret_post", "none"));
    d.put("code_challenge_methods_supported", List.of("S256"));
    d.put("claims_supported", List.of("sub", "iss", "aud", "exp", "iat", "auth_time", "nonce", "amr", "sid", "name", "email", "email_verified", "groups"));
    d.put("prompt_values_supported", List.of("none", "login", "consent", "select_account"));
    d.put("authorization_response_iss_parameter_supported", true);
    d.put("backchannel_logout_supported", true);
    d.put("backchannel_logout_session_supported", true);
    d.put("request_parameter_supported", false);
    d.put("request_uri_parameter_supported", false);
    return Response.ok(d).header("Cache-Control", "public, max-age=300").build();
  }

  @GET @Path("oauth-authorization-server")
  public Response metadata() { return discovery(); }
}
