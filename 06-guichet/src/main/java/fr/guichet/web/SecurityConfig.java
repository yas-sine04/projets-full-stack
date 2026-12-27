package fr.guichet.web;

import fr.guichet.org.Agent;
import jakarta.servlet.DispatcherType;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;

@Configuration
class SecurityConfig {
  private static final String CSP = "default-src 'self'; img-src 'self' data:; frame-ancestors 'none'; base-uri 'none'; form-action 'self'";

  @Bean
  SecurityFilterChain security(HttpSecurity http, AttemptFilter attempts, AuthenticationProvider login) throws Exception {
    var loginPage = new LoginUrlAuthenticationEntryPoint("/connexion");
    return http
        .authenticationProvider(login)
        .addFilterBefore(attempts, UsernamePasswordAuthenticationFilter.class)
        .authorizeHttpRequests(a -> a
            // La page d'erreur reprend la méthode de la requête refusée : elle doit rester lisible après un envoi.
            .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
            .requestMatchers("/reglages/**", "/equipe/**").hasRole("ADMIN")
            .requestMatchers("/demandes/**").authenticated()
            .requestMatchers("/", "/connexion", "/inscription", "/invitation/*", "/o/*", "/suivi/*").permitAll()
            .requestMatchers(HttpMethod.GET, "/style.css", "/icon.svg", "/schibsted-grotesk.woff2", "/webjars/**", "/actuator/health/**").permitAll()
            .anyRequest().denyAll())
        .formLogin(f -> f.loginPage("/connexion").usernameParameter("email").passwordParameter("password").defaultSuccessUrl("/demandes"))
        .logout(l -> l.logoutUrl("/deconnexion").logoutSuccessUrl("/connexion").permitAll())
        .exceptionHandling(e -> e.authenticationEntryPoint((request, response, cause) -> {
          // Rafraîchissement automatique après expiration : recharger la page mène à la connexion.
          if (request.getHeader("HX-Request") != null) {
            response.setHeader("HX-Refresh", "true");
            response.setStatus(401);
          } else {
            loginPage.commence(request, response, cause);
          }
        }))
        .headers(h -> h.contentSecurityPolicy(c -> c.policyDirectives(CSP))
            // Les liens de suivi sont secrets : ils ne doivent pas partir dans l'en-tête Referer.
            .referrerPolicy(r -> r.policy(ReferrerPolicy.SAME_ORIGIN)))
        .build();
  }

  @Bean
  PasswordEncoder passwords(@Value("${guichet.bcrypt-cost}") int cost) {
    return new BCryptPasswordEncoder(cost);
  }

  @Bean
  AuthenticationProvider login(JdbcClient db, PasswordEncoder passwords) {
    var decoy = passwords.encode("leurre");
    record Credentials(Agent agent, String hash) {}
    return new AuthenticationProvider() {
      @Override
      public Authentication authenticate(Authentication attempt) {
        var found = db.sql("SELECT id, org_id, email, name, password_hash, admin FROM find_login(?)").param(attempt.getName().strip())
            .query((r, i) -> new Credentials(new Agent(r.getLong(1), r.getLong(2), r.getString(3), r.getString(4), r.getBoolean(6)), r.getString(5))).optional();
        // Un mot de passe est toujours vérifié : la durée de réponse ne révèle pas si le compte existe.
        boolean valid = passwords.matches(String.valueOf(attempt.getCredentials()), found.map(Credentials::hash).orElse(decoy));
        if (found.isEmpty() || !valid) throw new BadCredentialsException("Identifiants incorrects");
        return authenticated(found.get().agent());
      }

      @Override
      public boolean supports(Class<?> type) {
        return UsernamePasswordAuthenticationToken.class.isAssignableFrom(type);
      }
    };
  }

  static Authentication authenticated(Agent agent) {
    var roles = agent.admin() ? List.of(new SimpleGrantedAuthority("ROLE_ADMIN")) : List.<SimpleGrantedAuthority>of();
    return UsernamePasswordAuthenticationToken.authenticated(agent, null, roles);
  }
}
