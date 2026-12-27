package fr.comptoir.payment;

import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import java.util.UUID;

@Entity
public class Payment {
  public enum Status {
    WAITING,
    FAILED,
    SUCCEEDED,
    /** Encaissé alors que la commande n'était plus valable : à rembourser. */
    REFUND_DUE
  }

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  private long orderId;
  private UUID reference;
  private long amountCents;

  @Enumerated(EnumType.STRING)
  private Status status;

  protected Payment() {}

  public Payment(long orderId, long amountCents) {
    this.orderId = orderId;
    this.amountCents = amountCents;
    this.reference = UUID.randomUUID();
    this.status = Status.WAITING;
  }

  void become(Status status) {
    this.status = status;
  }

  public long orderId() {
    return orderId;
  }

  public UUID reference() {
    return reference;
  }

  long amountCents() {
    return amountCents;
  }

  public Status status() {
    return status;
  }
}
