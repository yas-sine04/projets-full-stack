package fr.pouls.store;

import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/** Les étiquettes d'une série, triées par nom. Une étiquette vide n'existe pas. Immuable. */
public final class Labels implements Comparable<Labels> {
  public static final String NAME = "__name__";
  public static final Labels EMPTY = new Labels(new String[0]);

  private final String[] pairs;
  private final int hash;

  private Labels(String[] pairs) {
    this.pairs = pairs;
    this.hash = Arrays.hashCode(pairs);
  }

  public static Labels of(Map<String, String> map) {
    var sorted = map instanceof TreeMap<String, String> t && t.comparator() == null ? t : new TreeMap<>(map);
    var pairs = new String[sorted.size() * 2];
    int n = 0;
    for (var e : sorted.entrySet()) if (!e.getValue().isEmpty()) { pairs[n++] = e.getKey(); pairs[n++] = e.getValue(); }
    return n == 0 ? EMPTY : new Labels(n == pairs.length ? pairs : Arrays.copyOf(pairs, n));
  }

  public static Labels of(String... pairs) {
    var map = new TreeMap<String, String>();
    for (int i = 0; i < pairs.length; i += 2) map.put(pairs[i], pairs[i + 1]);
    return of(map);
  }

  public int size() { return pairs.length / 2; }
  public String key(int i) { return pairs[2 * i]; }
  public String value(int i) { return pairs[2 * i + 1]; }

  /** Vide si l'étiquette n'existe pas : le langage de requêtes ne distingue pas les deux. */
  public String get(String name) {
    for (int i = 0; i < pairs.length; i += 2) if (pairs[i].equals(name)) return pairs[i + 1];
    return "";
  }

  public String name() { return get(NAME); }

  public Map<String, String> asMap() {
    var map = new LinkedHashMap<String, String>();
    for (int i = 0; i < pairs.length; i += 2) map.put(pairs[i], pairs[i + 1]);
    return map;
  }

  public Labels with(String name, String value) {
    if (get(name).equals(value)) return this;
    var map = new TreeMap<>(asMap());
    map.put(name, value);
    return of(map);
  }

  public Labels only(Collection<String> names) { return filter(names, true); }
  public Labels without(Collection<String> names) { return filter(names, false); }
  public Labels withoutName() { return get(NAME).isEmpty() ? this : filter(java.util.List.of(NAME), false); }

  private Labels filter(Collection<String> names, boolean keep) {
    var kept = new String[pairs.length];
    int n = 0;
    for (int i = 0; i < pairs.length; i += 2) if (names.contains(pairs[i]) == keep) { kept[n++] = pairs[i]; kept[n++] = pairs[i + 1]; }
    return n == pairs.length ? this : n == 0 ? EMPTY : new Labels(Arrays.copyOf(kept, n));
  }

  @Override public int compareTo(Labels o) {
    for (int i = 0; i < Math.min(pairs.length, o.pairs.length); i++) {
      int c = pairs[i].compareTo(o.pairs[i]);
      if (c != 0) return c;
    }
    return pairs.length - o.pairs.length;
  }
  @Override public boolean equals(Object o) { return o == this || o instanceof Labels l && l.hash == hash && Arrays.equals(l.pairs, pairs); }
  @Override public int hashCode() { return hash; }

  @Override public String toString() {
    var s = new StringBuilder(name()).append('{');
    for (int i = 0; i < pairs.length; i += 2) {
      if (pairs[i].equals(NAME)) continue;
      if (s.charAt(s.length() - 1) != '{') s.append(',');
      s.append(pairs[i]).append("=\"").append(pairs[i + 1].replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n")).append('"');
    }
    return s.append('}').toString();
  }
}
