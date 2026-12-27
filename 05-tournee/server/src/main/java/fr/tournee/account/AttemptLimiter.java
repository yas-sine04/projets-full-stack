package fr.tournee.account;

import fr.tournee.ApiException;
import jakarta.enterprise.context.ApplicationScoped;
import java.util.HashMap;
import java.util.Map;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/** Limite les connexions et inscriptions par adresse et par minute. */
@ApplicationScoped
class AttemptLimiter {
  private final int limit;
  private final Map<String, Integer> counts = new HashMap<>();
  private long window;

  AttemptLimiter(@ConfigProperty(name = "tournee.attempts-per-minute") int limit) {
    this.limit = limit;
  }

  synchronized void check(String address) {
    long minute = System.currentTimeMillis() / 60_000;
    if (minute != window) {
      window = minute;
      counts.clear();
    }
    if (counts.merge(address, 1, Integer::sum) > limit) {
      throw new ApiException(429, "RATE_LIMITED", "Trop de tentatives. Réessayez dans une minute.");
    }
  }
}
