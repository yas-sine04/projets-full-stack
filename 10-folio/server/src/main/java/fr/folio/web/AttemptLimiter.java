package fr.folio.web;

import fr.folio.core.ApiException;

import java.util.HashMap;
import java.util.Map;

/** Nombre d'essais par adresse et par minute. */
public final class AttemptLimiter {
  private final int limit;
  private final Map<String, Integer> counts = new HashMap<>();
  private long window;

  AttemptLimiter(int limit) {
    this.limit = limit;
  }

  synchronized void check(String address) {
    long minute = System.currentTimeMillis() / 60_000;
    if (minute != window) {
      window = minute;
      counts.clear();
    }
    if (counts.merge(address, 1, Integer::sum) > limit) throw new ApiException(429, "TOO_MANY", "Trop de tentatives. Attendez une minute, puis réessayez.");
  }
}
