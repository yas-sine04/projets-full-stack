package fr.comptoir.order;

import jakarta.persistence.Embeddable;

@Embeddable
public record OrderLine(long productId, String productName, long unitPriceCents, int quantity) {
  long totalCents() {
    return Math.multiplyExact(unitPriceCents, quantity);
  }
}
