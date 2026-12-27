package fr.guichet.ticket;

public enum Priority {
  URGENT("Urgente"),
  HIGH("Haute"),
  NORMAL("Normale"),
  LOW("Basse");

  private final String label;

  Priority(String label) {
    this.label = label;
  }

  public String label() {
    return label;
  }
}
