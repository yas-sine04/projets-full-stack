package fr.pouls.store;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/** Pour chaque étiquette et chaque valeur, les séries qui la portent. */
final class Index<S> {
  private static final class Numbers {
    int[] values = new int[4];
    int size;
    void add(int n) {
      if (size == values.length) values = Arrays.copyOf(values, size * 2);
      values[size++] = n;
    }
  }

  private final Map<String, Map<String, Numbers>> postings = new HashMap<>();
  private final List<S> series = new ArrayList<>();
  private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();

  void add(Labels labels, S s) {
    lock.writeLock().lock();
    try {
      int number = series.size();
      series.add(s);
      for (int i = 0; i < labels.size(); i++) postings.computeIfAbsent(labels.key(i), k -> new HashMap<>()).computeIfAbsent(labels.value(i), k -> new Numbers()).add(number);
    } finally {
      lock.writeLock().unlock();
    }
  }

  List<S> find(List<Matcher> matchers) {
    lock.readLock().lock();
    try {
      BitSet found = null;
      // Les égalités d'abord : elles éliminent presque tout pour presque rien.
      for (var m : matchers.stream().sorted((a, b) -> a.op().compareTo(b.op())).toList()) {
        var values = postings.getOrDefault(m.label(), Map.of());
        var set = new BitSet(series.size());
        boolean absentToo = m.matches("");
        if (m.op() == Matcher.Op.EQUAL && !absentToo) mark(set, values.get(m.value()));
        else values.forEach((value, numbers) -> { if (m.matches(value) != absentToo) mark(set, numbers); });
        // Quand l'absence d'étiquette convient, on a relevé celles qui ne conviennent pas.
        if (absentToo) set.flip(0, series.size());
        if (found == null) found = set; else found.and(set);
        if (found.isEmpty()) return List.of();
      }
      if (found == null) return List.copyOf(series);
      var out = new ArrayList<S>(found.cardinality());
      found.stream().forEach(n -> out.add(series.get(n)));
      return out;
    } finally {
      lock.readLock().unlock();
    }
  }

  private static void mark(BitSet set, Numbers numbers) {
    if (numbers != null) for (int i = 0; i < numbers.size; i++) set.set(numbers.values[i]);
  }

  void names(Set<String> into) {
    lock.readLock().lock();
    try { into.addAll(postings.keySet()); } finally { lock.readLock().unlock(); }
  }
  void values(String label, Set<String> into) {
    lock.readLock().lock();
    try { into.addAll(postings.getOrDefault(label, Map.of()).keySet()); } finally { lock.readLock().unlock(); }
  }
  int size() {
    lock.readLock().lock();
    try { return series.size(); } finally { lock.readLock().unlock(); }
  }
}
