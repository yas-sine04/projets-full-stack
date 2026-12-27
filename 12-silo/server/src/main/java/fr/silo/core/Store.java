package fr.silo.core;

import fr.silo.core.Blobs.Blob;
import fr.silo.core.Catalog.Bucket;
import fr.silo.core.Catalog.Upload;
import fr.silo.core.Change.AccessKey;
import fr.silo.core.Change.Checksum;
import fr.silo.core.Change.Part;
import fr.silo.core.Change.Rule;
import fr.silo.core.Change.Version;
import fr.silo.core.Change.Versioning;
import fr.silo.core.Journal.Plan;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/** Les opérations de Silo, sans rien savoir du protocole. */
public final class Store implements AutoCloseable {
  /** Identifiant de la version d'un objet rangé sans historique. */
  public static final String NULL = "null";
  private static final long MIN_PART = 5 << 20;

  public final Layout layout;
  public final Catalog catalog = new Catalog();
  public final Blobs blobs;
  public final Journal journal;
  public final Caretaker caretaker;

  public Store(List<Path> disks, int parity, long reserve, long compactAt) throws IOException {
    layout = Layout.open(disks, parity);
    blobs = new Blobs(layout, reserve);
    journal = new Journal(layout, catalog, compactAt);
    catalog.onUnused = blobs::discard;
    caretaker = new Caretaker(this);
    journal.start();
    caretaker.start();
  }

  private static String touch(String bucket, String key) { return bucket + "/" + key; }

  public Bucket bucket(String name) {
    Bucket b = catalog.buckets.get(name);
    if (b == null) throw Refused.noBucket();
    return b;
  }

  private <T> T one(Change change, T answer, Set<String> touches) { return journal.change(touches, c -> new Plan<>(List.of(change), answer)); }

  // ---------------------------------------------------------------- compartiments

  public void createBucket(String name) {
    if (!name.matches("[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]") || name.contains("..") || name.matches("[0-9.]+")) {
      throw new Refused(400, "InvalidBucketName", "Un nom de compartiment compte de 3 à 63 caractères : minuscules, chiffres, points et tirets, avec une lettre ou un chiffre aux deux bouts.");
    }
    journal.change(Set.of(), c -> {
      if (c.buckets.containsKey(name)) throw new Refused(409, "BucketAlreadyOwnedByYou", "Ce compartiment existe déjà.");
      return new Plan<>(List.of(new Change.BucketSet(name, System.currentTimeMillis(), Versioning.OFF, List.of())), null);
    });
  }

  public void deleteBucket(String name) {
    journal.change(Set.of(), c -> {
      Bucket b = bucket(name);
      if (!b.objects.isEmpty()) throw new Refused(409, "BucketNotEmpty", "Ce compartiment contient encore des objets ou d'anciennes versions.");
      List<Change> changes = new ArrayList<>(List.of(new Change.BucketGone(name)));
      // Sans cela, les droits renaîtraient avec un compartiment du même nom.
      for (AccessKey k : c.keys.values()) {
        if (!k.grants().containsKey(name)) continue;
        Map<String, String> grants = new java.util.HashMap<>(k.grants());
        grants.remove(name);
        changes.add(new Change.KeySet(new AccessKey(k.id(), k.secret(), k.name(), k.admin(), grants, k.created())));
      }
      return new Plan<>(changes, null);
    });
  }

  public void configure(String name, Versioning versioning, List<Rule> rules) {
    journal.change(Set.of(), c -> {
      Bucket b = bucket(name);
      return new Plan<>(List.of(new Change.BucketSet(name, b.created, versioning == null ? b.versioning : versioning, rules == null ? b.rules : rules)), null);
    });
  }

  // ---------------------------------------------------------------- objets

  /** Ce qui décrit un objet, hors son contenu. */
  public record About(String etag, Map<String, String> headers, Map<String, String> tags, Checksum checksum) {}

  /** Conditions posées à une écriture : ne rien écraser, ou n'écraser que la version connue. */
  public record Condition(boolean absent, String etag) {
    public static final Condition NONE = new Condition(false, null);
  }

  public Version find(String bucket, String key, String id) {
    List<Version> versions = bucket(bucket).objects.getOrDefault(key, List.of());
    if (id == null) {
      if (versions.isEmpty()) throw Refused.noKey();
      return versions.getFirst();
    }
    return versions.stream().filter(v -> v.id().equals(id)).findFirst().orElseThrow(Refused::noVersion);
  }

  private Version add(List<Change> changes, String bucket, String key, Condition condition, Function<Version, Version> make) {
    Bucket b = bucket(bucket);
    Version current = b.objects.getOrDefault(key, List.of()).stream().findFirst().orElse(null);
    Version seen = current == null || current.marker() ? null : current;
    if (condition.absent && seen != null) throw Refused.precondition();
    if (condition.etag != null) {
      if (seen == null) throw Refused.noKey();
      if (!condition.etag.equals("*") && !condition.etag.equals(seen.etag())) throw Refused.precondition();
    }
    long now = System.currentTimeMillis();
    String id = b.versioning == Versioning.ENABLED ? UUID.randomUUID().toString().replace("-", "") : NULL;
    Version version = make.apply(new Version(id, Math.max(now, current == null ? 0 : current.order() + 1), now, 0, null, false, null, false, null, null, null));
    changes.add(new Change.VersionSet(bucket, key, version));
    return version;
  }

  /** Range un contenu déjà écrit. Quoi qu'il arrive, le contenu est ensuite inscrit ou effacé. */
  public Version put(String bucket, String key, Blob blob, About about, Condition condition) {
    boolean kept = false;
    try {
      Version version = journal.change(Set.of(touch(bucket, key)), c -> {
        List<Change> changes = new ArrayList<>();
        Version v = add(changes, bucket, key, condition, n -> new Version(n.id(), n.order(), n.time(), blob.size(), about.etag, false, blob.size() == 0 ? null : List.of(blob), false, about.headers, about.tags, about.checksum));
        return new Plan<>(changes, v);
      });
      kept = blob.size() > 0;
      return version;
    } finally {
      blobs.settled(blob, kept || catalog.uses(blob.id()));
    }
  }

  /** Copie sans relire ni réécrire le contenu : les deux objets le partagent. headers ou tags null : ceux de l'original. */
  public Version copy(String fromBucket, String fromKey, Version source, String bucket, String key, Map<String, String> headers, Map<String, String> tags, Condition condition) {
    return journal.change(new HashSet<>(List.of(touch(fromBucket, fromKey), touch(bucket, key))), c -> {
      Version now = find(fromBucket, fromKey, source.id());
      if (now.marker()) throw Refused.noKey();
      List<Change> changes = new ArrayList<>();
      Version v = add(changes, bucket, key, condition, n -> new Version(n.id(), n.order(), n.time(), now.size(), now.etag(), false, now.blobs(), now.multipart(), headers == null ? now.headers() : headers, tags == null ? now.tags() : tags, now.checksum()));
      return new Plan<>(changes, v);
    });
  }

  public void tag(String bucket, String key, String id, Map<String, String> tags) {
    journal.change(Set.of(touch(bucket, key)), c -> {
      Version v = find(bucket, key, id);
      if (v.marker()) throw Refused.noKey();
      return new Plan<>(List.of(new Change.VersionSet(bucket, key, new Version(v.id(), v.order(), v.time(), v.size(), v.etag(), false, v.blobs(), v.multipart(), v.headers(), tags, v.checksum()))), null);
    });
  }

  public record Target(String key, String id) {}

  /** id : version retirée ou marqueur posé, null s'il n'y avait pas d'historique. */
  public record Deleted(String key, String id, boolean marker) {}

  public List<Deleted> delete(String bucket, List<Target> targets) {
    if (targets.stream().map(Target::key).distinct().count() < targets.size()) {
      // Deux versions d'une même clé : une demande après l'autre, chacune voyant la précédente.
      return targets.stream().map(t -> delete(bucket, List.of(t)).getFirst()).toList();
    }
    Set<String> touches = new HashSet<>();
    targets.forEach(t -> touches.add(touch(bucket, t.key)));
    if (touches.isEmpty()) return List.of();
    return journal.change(touches, c -> {
      Bucket b = bucket(bucket);
      List<Change> changes = new ArrayList<>();
      List<Deleted> answer = new ArrayList<>();
      for (Target t : targets) {
        List<Version> versions = b.objects.getOrDefault(t.key, List.of());
        if (t.id != null) {
          Version v = versions.stream().filter(x -> x.id().equals(t.id)).findFirst().orElse(null);
          if (v != null) changes.add(new Change.VersionGone(bucket, t.key, t.id));
          answer.add(new Deleted(t.key, t.id, v != null && v.marker()));
        } else if (b.versioning == Versioning.OFF) {
          if (!versions.isEmpty()) changes.add(new Change.VersionGone(bucket, t.key, NULL));
          answer.add(new Deleted(t.key, null, false));
        } else {
          Version marker = add(changes, bucket, t.key, Condition.NONE, n -> new Version(n.id(), n.order(), n.time(), 0, null, true, null, false, null, null, null));
          answer.add(new Deleted(t.key, marker.id(), true));
        }
      }
      return new Plan<>(changes, answer);
    });
  }

  /** Lit une portion d'une version, à cheval sur plusieurs contenus s'il le faut. */
  public void read(Version version, long from, long length, OutputStream out) throws IOException {
    for (Blob blob : version.blobs()) {
      if (length <= 0) return;
      if (from >= blob.size()) { from -= blob.size(); continue; }
      long part = Math.min(length, blob.size() - from);
      blobs.read(blob, from, part, out);
      from = 0;
      length -= part;
    }
  }

  /** Réserve une version pour la lire : elle peut être supprimée entre-temps, son contenu reste jusqu'à {@link #release}. */
  public Version hold(String bucket, String key, String id) {
    while (true) {
      Version v = find(bucket, key, id);
      v.blobs().forEach(b -> blobs.hold(b.id()));
      if (v.blobs().stream().allMatch(b -> catalog.uses(b.id()))) return v;
      // Remplacée à l'instant : la relecture trouvera la nouvelle.
      release(v);
    }
  }

  public void release(Version version) { version.blobs().forEach(b -> blobs.release(b.id())); }

  // ---------------------------------------------------------------- envois en plusieurs parties

  public Upload upload(String bucket, String key, String id) {
    Upload u = bucket(bucket).uploads.get(id);
    if (u == null || !u.about.key().equals(key)) throw Refused.noUpload();
    return u;
  }

  public String startUpload(String bucket, String key, Map<String, String> headers, Map<String, String> tags, String algorithm, boolean whole) {
    String id = UUID.randomUUID().toString().replace("-", "");
    return journal.change(Set.of(touch(bucket, key)), c -> {
      bucket(bucket);
      return new Plan<>(List.of(new Change.UploadSet(bucket, id, key, System.currentTimeMillis(), headers, tags, algorithm, whole)), id);
    });
  }

  public Part putPart(String bucket, String key, String id, int number, Blob blob, String etag, Checksum checksum) {
    if (number < 1 || number > 10_000) { blobs.settled(blob, false); throw Refused.argument("Le numéro de partie va de 1 à 10000."); }
    try {
      return journal.change(Set.of(touch(bucket, key)), c -> {
        upload(bucket, key, id);
        Part part = new Part(number, System.currentTimeMillis(), etag, blob, checksum);
        return new Plan<>(List.of(new Change.PartSet(bucket, id, part)), part);
      });
    } finally {
      blobs.settled(blob, catalog.uses(blob.id()));
    }
  }

  public record Chosen(int number, String etag, String checksum) {}

  public Version complete(String bucket, String key, String id, List<Chosen> chosen, Condition condition) {
    return journal.change(Set.of(touch(bucket, key)), c -> {
      Upload u = upload(bucket, key, id);
      if (chosen.isEmpty()) throw new Refused(400, "MalformedXML", "Aucune partie n'est indiquée.");
      List<Blob> contents = new ArrayList<>();
      MessageDigest md5 = Checksums.sha("MD5");
      String algorithm = u.about.algorithm();
      List<Part> parts = new ArrayList<>();
      long size = 0;
      int before = 0;
      for (Chosen w : chosen) {
        if (w.number <= before) throw new Refused(400, "InvalidPartOrder", "Les parties doivent être données dans l'ordre.");
        before = w.number;
      }
      for (Chosen w : chosen) {
        Part p = u.parts.get(w.number);
        if (p == null || !p.etag().equals(w.etag) || w.checksum != null && p.checksum() != null && !w.checksum.equals(p.checksum().value())) {
          throw new Refused(400, "InvalidPart", "La partie " + w.number + " n'a pas été reçue, ou son empreinte diffère.");
        }
        if (w != chosen.getLast() && p.blob().size() < MIN_PART) throw new Refused(400, "EntityTooSmall", "Seule la dernière partie peut faire moins de 5 Mio.");
        md5.update(HexFormat.of().parseHex(p.etag()));
        if (p.blob().size() > 0) contents.add(p.blob());
        size += p.blob().size();
        parts.add(p);
      }
      String etag = HexFormat.of().formatHex(md5.digest()) + "-" + parts.size();
      Checksum checksum = algorithm == null ? null : combine(algorithm, u.about.whole(), parts);
      long total = size;
      List<Change> changes = new ArrayList<>();
      Version v = add(changes, bucket, key, condition, n -> new Version(n.id(), n.order(), n.time(), total, etag, false, contents, true, u.about.headers(), u.about.tags(), checksum));
      // Après l'objet : ses contenus ne sont ainsi jamais sans usage.
      changes.add(new Change.UploadGone(bucket, id));
      return new Plan<>(changes, v);
    });
  }

  private static Checksum combine(String algorithm, boolean whole, List<Part> parts) {
    if (parts.stream().anyMatch(p -> p.checksum() == null)) return null;
    Base64.Decoder decoder = Base64.getDecoder();
    if (!whole) {
      var sum = Checksums.of(algorithm);
      for (Part p : parts) { byte[] v = decoder.decode(p.checksum().value()); sum.update(v, v.length); }
      return new Checksum(algorithm, sum.base64() + "-" + parts.size(), false);
    }
    byte[] joined = null;
    for (Part p : parts) {
      byte[] v = decoder.decode(p.checksum().value());
      joined = joined == null ? v : Checksums.join(algorithm, joined, v, p.blob().size());
    }
    return new Checksum(algorithm, Base64.getEncoder().encodeToString(joined), true);
  }

  public void abort(String bucket, String key, String id) {
    journal.change(Set.of(touch(bucket, key)), c -> {
      upload(bucket, key, id);
      return new Plan<>(List.of(new Change.UploadGone(bucket, id)), null);
    });
  }

  // ---------------------------------------------------------------- listes

  /** Un objet, une version, ou un dossier (version null). */
  public record Entry(String key, Version version, boolean latest) {}

  /** next, nextId : par où reprendre, null si tout est dit. */
  public record Page(List<Entry> entries, String next, String nextId) {}

  /**
   * Objets dans l'ordre de leur clé, regroupés par dossier si delimiter est donné.
   *
   * @param after reprend après cette clé ou ce dossier
   * @param afterId avec history : reprend après cette version de la clé after
   */
  public Page list(String bucket, String prefix, String delimiter, String after, String afterId, int max, boolean history) {
    var objects = bucket(bucket).objects;
    List<Entry> entries = new ArrayList<>();
    if (max == 0) return new Page(entries, null, null);
    String at = prefix;
    boolean inclusive = true;
    if (after != null && Catalog.BYTES.compare(after, prefix) >= 0) { at = after; inclusive = afterId != null; }
    String lastKey = null, lastId = null;
    while (true) {
      var found = inclusive ? objects.ceilingEntry(at) : objects.higherEntry(at);
      if (found == null || !found.getKey().startsWith(prefix)) return new Page(entries, null, null);
      String key = found.getKey();
      at = key;
      inclusive = false;
      List<Version> versions = found.getValue();
      if (!history && versions.getFirst().marker()) continue;
      int cut = delimiter.isEmpty() ? -1 : key.indexOf(delimiter, prefix.length());
      if (cut >= 0) {
        String folder = key.substring(0, cut + delimiter.length());
        // Saute d'un coup le contenu du dossier, sans jamais reculer.
        String jump = folder + "\uDBFF\uDFFF";
        if (Catalog.BYTES.compare(jump, key) > 0) at = jump;
        if (folder.equals(after) || folder.equals(lastKey)) continue;
        if (entries.size() == max) return new Page(entries, lastKey, lastId);
        entries.add(new Entry(folder, null, false));
        lastKey = folder;
        lastId = null;
        continue;
      }
      boolean skipping = afterId != null && key.equals(after);
      for (Version v : history ? versions : versions.subList(0, 1)) {
        if (skipping) { skipping = !v.id().equals(afterId); continue; }
        if (entries.size() == max) return new Page(entries, lastKey, lastId);
        entries.add(new Entry(key, v, v == versions.getFirst()));
        lastKey = key;
        lastId = v.id();
      }
    }
  }

  // ---------------------------------------------------------------- clés

  public void saveKey(AccessKey key) { one(new Change.KeySet(key), null, Set.of()); }

  public void deleteKey(String id) { one(new Change.KeyGone(id), null, Set.of()); }

  @Override
  public void close() throws IOException {
    caretaker.close();
    journal.close();
    layout.close();
  }
}
