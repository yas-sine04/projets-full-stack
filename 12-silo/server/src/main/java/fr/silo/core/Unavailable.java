package fr.silo.core;

/** Trop de disques manquent pour répondre, ou plus assez de place : la demande peut être refaite plus tard. */
public final class Unavailable extends RuntimeException {
  public Unavailable(String message) {
    super(message);
  }
}
