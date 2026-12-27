package fr.loupe.index;

import java.io.IOException;

/** Fichier d'index abîmé, tronqué ou d'une autre version : l'index doit être reconstruit. */
public class CorruptIndexException extends IOException {
  public CorruptIndexException(String message, Throwable cause) {
    super(message, cause);
  }
}
