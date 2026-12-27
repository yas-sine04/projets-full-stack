package fr.comptoir.web;

import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.CsrfConfigurer;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;

@Configuration
class SecurityConfig {
  private static final String CSP =
      "default-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; "
          + "frame-ancestors 'none'; base-uri 'none'; form-action 'self'";

  @Bean
  SecurityFilterChain security(HttpSecurity http, SecurityContextRepository contexts) throws Exception {
    return http
        // Jeton dans un cookie lisible par l'interface, à renvoyer en en-tête : un autre site ne peut pas le lire.
        .csrf(CsrfConfigurer::spa)
        .csrf(c -> c.ignoringRequestMatchers("/api/payments/webhook")) // authentifié par signature
        .securityContext(c -> c.securityContextRepository(contexts))
        .authorizeHttpRequests(a -> a
            .requestMatchers("/api/admin/**").hasRole("ADMIN")
            .requestMatchers("/api/orders/**", "/api/simulator/**").authenticated()
            .requestMatchers(HttpMethod.GET, "/**").permitAll()
            .requestMatchers("/api/session", "/api/accounts", "/api/payments/webhook").permitAll()
            .anyRequest().denyAll())
        .exceptionHandling(e -> e
            .authenticationEntryPoint((q, r, x) -> write(r, 401, "UNAUTHENTICATED", "Connectez-vous pour continuer."))
            .accessDeniedHandler((q, r, x) -> write(r, 403, "FORBIDDEN", "Action refusée.")))
        .headers(h -> h.contentSecurityPolicy(c -> c.policyDirectives(CSP)))
        .requestCache(c -> c.disable())
        .formLogin(f -> f.disable())
        .httpBasic(b -> b.disable())
        .logout(l -> l.disable())
        .build();
  }

  private static void write(HttpServletResponse response, int status, String code, String message) throws IOException {
    response.setStatus(status);
    response.setContentType("application/json;charset=UTF-8");
    response.getWriter().write("{\"code\":\"%s\",\"message\":\"%s\",\"details\":null}".formatted(code, message));
  }

  @Bean
  SecurityContextRepository contexts() {
    return new HttpSessionSecurityContextRepository();
  }

  @Bean
  PasswordEncoder passwords(@Value("${comptoir.bcrypt-cost:12}") int cost) {
    return new BCryptPasswordEncoder(cost);
  }

  /** La connexion passe par SessionController ; ce bean évite seulement que Spring Boot crée un compte par défaut. */
  @Bean
  UserDetailsService noDefaultUser() {
    return name -> {
      throw new UsernameNotFoundException(name);
    };
  }
}
