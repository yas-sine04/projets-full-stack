package fr.guichet.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Limite, par adresse et par minute, les envois possibles sans être connecté. */
@Component
class AttemptFilter extends OncePerRequestFilter {
  private final int limit;
  private final Map<String, Integer> counts = new HashMap<>();
  private long window;

  AttemptFilter(@Value("${guichet.attempts-per-minute}") int limit) {
    this.limit = limit;
  }

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    return !request.getMethod().equals("POST") || !request.getServletPath().matches("/(connexion|inscription|(invitation|o|suivi)/.*)");
  }

  @Override
  protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws ServletException, IOException {
    if (allow(request.getRemoteAddr())) chain.doFilter(request, response);
    else response.sendError(429);
  }

  private synchronized boolean allow(String address) {
    long minute = System.currentTimeMillis() / 60_000;
    if (minute != window) {
      window = minute;
      counts.clear();
    }
    return counts.merge(address, 1, Integer::sum) <= limit;
  }

  /** Déjà placé dans la chaîne de sécurité : pas d'enregistrement supplémentaire auprès du conteneur. */
  @Configuration
  static class Registration {
    @Bean
    FilterRegistrationBean<AttemptFilter> attemptFilterRegistration(AttemptFilter filter) {
      var registration = new FilterRegistrationBean<>(filter);
      registration.setEnabled(false);
      return registration;
    }
  }
}
