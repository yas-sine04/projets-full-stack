package fr.silo.core;

import fr.silo.core.Blobs.Blob;
import fr.silo.core.Change.AccessKey;
import fr.silo.core.Change.Part;
import fr.silo.core.Change.Rule;
import fr.silo.core.Change.Version;
import fr.silo.core.Change.Versioning;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentNavigableMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Tout ce que Silo sait, en mémoire : compartiments, objets, envois en cours, clés. Un seul fil le modifie, celui du
 * journal ; chacun peut le lire sans attendre, car les valeurs rangées ne changent jamais.
 */
public final class Catalog {
  /** Ordre des octets UTF-8, celui de S3. Celui de String diffère au-delà de U+FFFF. */
  public static final Comparator<String> BYTES = (a, b) -> {
    int n = Math.min(a.length(), b.length());
    for (int i = 0; i < n; i++) {
      char x = a.charAt(i), y = b.charAt(i);
      if (x == y) continue;
      boolean high = Character.isSurrogate(x), other = Character.isSurrogate(y);
      return high == other ? Character.compare(x, y) : high ? 1 : -1;
    }
    return Integer.compare(a.length(), b.length());
  };

  public static final class Bucket {
    public final String name;
    public volatile long created;
    public volatile Versioning versioning = Versioning.OFF;
    public volatile List<Rule> rules = List.of();
    /** Versions de chaque clé, la plus récente d'abord. Jamais vide. */
    public final ConcurrentNavigableMap<String, List<Version>> objects = new ConcurrentSkipListMap<>(BYTES);
    public final Map<String, Upload> uploads = new ConcurrentHashMap<>();
    /** Objets visibles, et place prise par toutes les versions. */
    public final AtomicLong count = new AtomicLong();
    public final AtomicLong bytes = new AtomicLong();

    Bucket(String name) { this.name = name; }
  }

  public static final class Upload {
    public final Change.UploadSet about;
    public final ConcurrentNavigableMap<Integer, Part> parts = new ConcurrentSkipListMap<>();

    Upload(Change.UploadSet about) { this.about = about; }
  }

  private record Use(Blob blob, int count) {}

  public final ConcurrentNavigableMap<String, Bucket> buckets = new ConcurrentSkipListMap<>();
  public final Map<String, AccessKey> keys = new ConcurrentHashMap<>();
  /** Contenus et nombre d'endroits qui en parlent : une copie d'objet partage le contenu de l'original. */
  private final Map<String, Use> uses = new ConcurrentHashMap<>();
  volatile Consumer<String> onUnused = id -> {};

  public boolean uses(String blob) { return uses.containsKey(blob); }
  public Iterable<Blob> blobs() { return () -> uses.values().stream().map(Use::blob).iterator(); }
  public int blobCount() { return uses.size(); }

  void apply(List<Change> changes) { changes.forEach(this::apply); }

  private void apply(Change change) {
    switch (change) {
      case Change.BucketSet c -> {
        Bucket b = buckets.computeIfAbsent(c.name(), Bucket::new);
        b.created = c.created();
        b.versioning = c.versioning();
        b.rules = c.rules() == null ? List.of() : List.copyOf(c.rules());
      }
      case Change.BucketGone c -> {
        Bucket b = buckets.remove(c.name());
        if (b == null) return;
        b.objects.values().forEach(vs -> vs.forEach(this::drop));
        b.uploads.values().forEach(u -> u.parts.values().forEach(p -> drop(p.blob())));
      }
      case Change.VersionSet c -> {
        c.version().blobs().forEach(this::use);
        change(c.bucket(), c.key(), c.version().id(), c.version());
      }
      case Change.VersionGone c -> change(c.bucket(), c.key(), c.id(), null);
      case Change.UploadSet c -> {
        Bucket b = buckets.get(c.bucket());
        if (b != null) b.uploads.computeIfAbsent(c.id(), id -> new Upload(c));
      }
      case Change.PartSet c -> {
        Bucket b = buckets.get(c.bucket());
        Upload u = b == null ? null : b.uploads.get(c.upload());
        if (u == null) return;
        use(c.part().blob());
        Part old = u.parts.put(c.part().number(), c.part());
        if (old != null) drop(old.blob());
      }
      case Change.UploadGone c -> {
        Bucket b = buckets.get(c.bucket());
        Upload u = b == null ? null : b.uploads.remove(c.id());
        if (u != null) u.parts.values().forEach(p -> drop(p.blob()));
      }
      case Change.KeySet c -> keys.put(c.key().id(), c.key());
      case Change.KeyGone c -> keys.remove(c.id());
    }
  }

  /** Remplace la version id de la clé par next, ou la retire. */
  private void change(String bucket, String key, String id, Version next) {
    Bucket b = buckets.get(bucket);
    if (b == null) { if (next != null) drop(next); return; }
    List<Version> before = b.objects.getOrDefault(key, List.of());
    List<Version> after = new ArrayList<>(before.size() + 1);
    Version old = null;
    boolean placed = next == null;
    for (Version v : before) {
      if (v.id().equals(id)) { old = v; continue; }
      if (!placed && next.order() > v.order()) { after.add(next); placed = true; }
      after.add(v);
    }
    if (!placed) after.add(next);
    if (after.isEmpty()) b.objects.remove(key);
    else b.objects.put(key, List.copyOf(after));
    b.count.addAndGet(visible(after) - visible(before));
    b.bytes.addAndGet((next == null ? 0 : next.size()) - (old == null ? 0 : old.size()));
    if (old != null) drop(old);
  }

  private static int visible(List<Version> versions) { return versions.isEmpty() || versions.getFirst().marker() ? 0 : 1; }

  private void use(Blob blob) { uses.merge(blob.id(), new Use(blob, 1), (a, b) -> new Use(blob, a.count + 1)); }
  private void drop(Version v) { v.blobs().forEach(this::drop); }

  private void drop(Blob blob) {
    if (blob != null && uses.computeIfPresent(blob.id(), (id, u) -> u.count == 1 ? null : new Use(blob, u.count - 1)) == null) onUnused.accept(blob.id());
  }

  /** L'état entier, en modifications à rejouer sur un catalogue vide. */
  void dump(Consumer<Change> out) {
    keys.values().forEach(k -> out.accept(new Change.KeySet(k)));
    for (Bucket b : buckets.values()) {
      out.accept(new Change.BucketSet(b.name, b.created, b.versioning, b.rules));
      b.objects.forEach((key, versions) -> versions.forEach(v -> out.accept(new Change.VersionSet(b.name, key, v))));
      for (Upload u : b.uploads.values()) {
        out.accept(u.about);
        u.parts.values().forEach(p -> out.accept(new Change.PartSet(b.name, u.about.id(), p)));
      }
    }
  }
}
