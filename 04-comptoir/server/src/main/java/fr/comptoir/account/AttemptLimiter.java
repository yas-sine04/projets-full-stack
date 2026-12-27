package fr.comptoir.account;

import fr.comptoir.web.ApiException;
import java.time.Clock;
import java.util.HashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** Limite les tentatives de connexion et d'inscription par adresse et par minute, sur chaque instance. */
@Component
class AttemptLimiter {
  private final Clock clock;
  private final int limit;
  private final Map<String, Integer> counts = new HashMap<>();
  private long window;

  AttemptLimiter(Clock clock, @Value("${comptoir.attempts-per-minute:10}") int limit) {
    this.clock = clock;
    this.limit = limit;
  }

  synchronized void check(String address) {
    long minute = clock.millis() / 60_000;
    if (minute != window) {
      window = minute;
      counts.clear();
    }
    if (counts.merge(address, 1, Integer::sum) > limit) {
      throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED", "Trop de tentatives. Réessayez dans une minute.");
    }
  }
}
