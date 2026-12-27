package fr.comptoir.order;

import jakarta.persistence.CollectionTable;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OrderBy;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.hibernate.annotations.BatchSize;

@Entity
public class CustomerOrder {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  private long accountId;
  private UUID idempotencyKey;

  @Enumerated(EnumType.STRING)
  private OrderStatus status;

  private long totalCents;
  private Instant createdAt;
  private Instant expiresAt;

  @ElementCollection
  @CollectionTable(name = "order_line", joinColumns = @JoinColumn(name = "order_id"))
  @OrderBy("productId")
  @BatchSize(size = 50) // évite une requête par commande dans les listes
  private List<OrderLine> lines = new ArrayList<>();

  protected CustomerOrder() {}

  CustomerOrder(long accountId, UUID idempotencyKey, List<OrderLine> lines, Instant now, Duration window) {
    this.accountId = accountId;
    this.idempotencyKey = idempotencyKey;
    this.lines.addAll(lines);
    this.totalCents = lines.stream().mapToLong(OrderLine::totalCents).reduce(0, Math::addExact);
    this.status = OrderStatus.PENDING;
    this.createdAt = now;
    this.expiresAt = now.plus(window);
  }

  /** Change d'état si le cycle de vie le permet ; renvoie false sinon. */
  public boolean become(OrderStatus next) {
    if (!status.canBecome(next)) return false;
    status = next;
    return true;
  }

  /** Quantité par article, dans l'ordre des identifiants. */
  Map<Long, Integer> quantities() {
    var out = new TreeMap<Long, Integer>();
    lines.forEach(l -> out.put(l.productId(), l.quantity()));
    return out;
  }

  public Long id() {
    return id;
  }

  public long accountId() {
    return accountId;
  }

  public OrderStatus status() {
    return status;
  }

  public long totalCents() {
    return totalCents;
  }

  Instant createdAt() {
    return createdAt;
  }

  Instant expiresAt() {
    return expiresAt;
  }

  List<OrderLine> lines() {
    return List.copyOf(lines);
  }
}
