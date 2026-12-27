package fr.enclume.repo;

/** Dépôt vu par quelqu'un. role est null pour quelqu'un d'extérieur, qui peut quand même lire un dépôt public. */
public record Repo(long id, long ownerId, String owner, String name, String description, boolean isPrivate, String defaultBranch, Role role) {
  public String fullName() {
    return owner + "/" + name;
  }

  public boolean allows(Role wanted) {
    return role == null ? !isPrivate && wanted == Role.READ : role.compareTo(wanted) >= 0;
  }
}
