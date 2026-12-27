package fr.pouls.intake;

import fr.pouls.intake.Exposition.Meta;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/** Le type et la description des mesures, tels que les cibles les donnent. Revient tout seul au relevé suivant. */
public final class Metadata {
  private static final int LIMIT = 50_000;
  private final Map<String, Meta> all = new ConcurrentHashMap<>();
  public void add(Map<String, Meta> metas) { if (all.size() < LIMIT) all.putAll(metas); }
  public Map<String, Meta> all() { return new TreeMap<>(all); }
}
