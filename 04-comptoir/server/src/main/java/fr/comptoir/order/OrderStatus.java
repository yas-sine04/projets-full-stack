package fr.comptoir.order;

/** Cycle de vie : en attente de paiement, puis payée et expédiée, ou bien annulée ou expirée. */
public enum OrderStatus {
  PENDING,
  PAID,
  SHIPPED,
  CANCELLED,
  EXPIRED;

  boolean canBecome(OrderStatus next) {
    return switch (this) {
      case PENDING -> next == PAID || next == CANCELLED || next == EXPIRED;
      case PAID -> next == SHIPPED;
      case SHIPPED, CANCELLED, EXPIRED -> false;
    };
  }
}
