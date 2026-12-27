package fr.guichet.ticket;

import java.time.Instant;

/** Élément du fil d'une demande. */
public record Entry(long id, Kind kind, String author, String body, Instant createdAt) {
  public enum Kind {
    REQUEST,
    REPLY,
    /** Note interne, jamais montrée au demandeur. */
    NOTE,
    /** Trace d'un changement, jamais montrée au demandeur. */
    EVENT
  }
}
