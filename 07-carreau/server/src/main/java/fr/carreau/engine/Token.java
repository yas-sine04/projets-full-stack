package fr.carreau.engine;

/** Élément d'une formule, avec sa position dans le texte pour pouvoir le remplacer sans toucher au reste. */
record Token(Kind kind, String text, int start, int end) {
  enum Kind {
    NUMBER,
    TEXT,
    NAME,
    REF,
    ERROR,
    OPERATOR,
    OPEN,
    CLOSE,
    SEPARATOR,
    COLON,
    END
  }

  boolean is(String operator) {
    return kind == Kind.OPERATOR && text.equals(operator);
  }
}
