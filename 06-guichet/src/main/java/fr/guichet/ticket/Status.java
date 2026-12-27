package fr.guichet.ticket;

public enum Status {
  OPEN("À traiter"),
  WAITING("En attente du demandeur"),
  SOLVED("Résolue");

  private final String label;

  Status(String label) {
    this.label = label;
  }

  public String label() {
    return label;
  }
}
