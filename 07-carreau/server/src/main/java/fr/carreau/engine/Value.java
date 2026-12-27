package fr.carreau.engine;

import java.math.BigDecimal;

/** Résultat d'une cellule. */
public sealed interface Value {
  record Num(BigDecimal value) implements Value {
    /** 1,0 et 1,00 sont la même valeur : le zéro final d'un BigDecimal ne doit pas compter dans l'égalité. */
    public Num {
      value = value.signum() == 0 ? BigDecimal.ZERO : value.stripTrailingZeros();
    }
  }

  record Text(String value) implements Value {}

  record Bool(boolean value) implements Value {}

  record Blank() implements Value {}

  enum Err implements Value {
    DIV0("#DIV/0!"),
    VALUE("#VALEUR!"),
    REF("#REF!"),
    NAME("#NOM?"),
    NUM("#NOMBRE!"),
    NA("#N/A"),
    CYCLE("#CYCLE!"),
    SYNTAX("#SYNTAXE!");

    private final String code;

    Err(String code) {
      this.code = code;
    }

    public String code() {
      return code;
    }
  }

  Blank BLANK = new Blank();
}
