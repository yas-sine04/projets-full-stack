package fr.silo.core;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import fr.silo.core.Blobs.Blob;
import java.util.List;
import java.util.Map;

/**
 * Une modification du catalogue. Le journal n'est fait que de cela.
 *
 * <p>Chacune décrit un état, jamais une différence : la rejouer deux fois ne change rien. Un instantané peut donc être
 * pris pendant que le service continue.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "t")
@JsonSubTypes({
  @JsonSubTypes.Type(value = Change.BucketSet.class, name = "bucket"),
  @JsonSubTypes.Type(value = Change.BucketGone.class, name = "bucket-"),
  @JsonSubTypes.Type(value = Change.VersionSet.class, name = "version"),
  @JsonSubTypes.Type(value = Change.VersionGone.class, name = "version-"),
  @JsonSubTypes.Type(value = Change.UploadSet.class, name = "upload"),
  @JsonSubTypes.Type(value = Change.PartSet.class, name = "part"),
  @JsonSubTypes.Type(value = Change.UploadGone.class, name = "upload-"),
  @JsonSubTypes.Type(value = Change.KeySet.class, name = "key"),
  @JsonSubTypes.Type(value = Change.KeyGone.class, name = "key-"),
})
@JsonInclude(JsonInclude.Include.NON_EMPTY)
public sealed interface Change {
  record BucketSet(String name, long created, Versioning versioning, List<Rule> rules) implements Change {}
  record BucketGone(String name) implements Change {}
  record VersionSet(String bucket, String key, Version version) implements Change {}
  record VersionGone(String bucket, String key, String id) implements Change {}
  record UploadSet(String bucket, String id, String key, long time, Map<String, String> headers, Map<String, String> tags, String algorithm, boolean whole) implements Change {}
  record PartSet(String bucket, String upload, Part part) implements Change {}
  record UploadGone(String bucket, String id) implements Change {}
  record KeySet(AccessKey key) implements Change {}
  record KeyGone(String id) implements Change {}

  enum Versioning { OFF, ENABLED, SUSPENDED }

  /** Nettoyage automatique. Un nombre de jours à 0 : la règle ne s'en occupe pas. */
  @JsonInclude(JsonInclude.Include.NON_DEFAULT)
  record Rule(String id, String prefix, boolean enabled, int days, int oldVersionDays, int uploadDays, boolean loneMarkers) {}

  /** Empreinte demandée par le client. whole : calculée sur tout l'objet, et non sur les empreintes des parties. */
  record Checksum(String algorithm, String value, boolean whole) {}

  /** Une version d'un objet. order : numéro croissant, la plus grande est la version courante. */
  @JsonInclude(JsonInclude.Include.NON_EMPTY)
  record Version(String id, long order, long time, long size, String etag, boolean marker, List<Blob> blobs, boolean multipart, Map<String, String> headers, Map<String, String> tags, Checksum checksum) {
    public Version {
      blobs = blobs == null ? List.of() : List.copyOf(blobs);
      headers = headers == null ? Map.of() : headers;
      tags = tags == null ? Map.of() : tags;
    }
  }

  @JsonInclude(JsonInclude.Include.NON_EMPTY)
  record Part(int number, long time, String etag, Blob blob, Checksum checksum) {}

  /** Clé d'accès. Une clé d'administration peut tout ; les autres ont « read » ou « write » compartiment par compartiment. */
  record AccessKey(String id, String secret, String name, boolean admin, Map<String, String> grants, long created) {
    public AccessKey {
      grants = grants == null ? Map.of() : grants;
    }
  }
}
