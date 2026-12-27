package fr.carreau.book;

public enum Role {
  OWNER,
  EDITOR,
  VIEWER;

  boolean edits() {
    return this != VIEWER;
  }
}
