package fr.guichet.ticket;

import java.time.Instant;

/** Demande de support. Les échéances sont nulles quand le délai ne court pas. */
public record Ticket(
    long id, int number, String requesterName, String requesterEmail, String subject, Status status, Priority priority,
    Long assigneeId, String assigneeName, int version, Instant createdAt, Instant updatedAt,
    Instant responseDueAt, Instant respondedAt, long usedSeconds, Instant runningSince, Instant resolutionDueAt) {

  /** Prochaine échéance à tenir, ou null si rien n'est attendu de l'équipe. */
  public Instant nextDueAt() {
    if (status != Status.OPEN) return null;
    return respondedAt == null && responseDueAt.isBefore(resolutionDueAt) ? responseDueAt : resolutionDueAt;
  }
}
