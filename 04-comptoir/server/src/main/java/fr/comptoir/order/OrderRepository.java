package fr.comptoir.order;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface OrderRepository extends JpaRepository<CustomerOrder, Long> {
  Optional<CustomerOrder> findByAccountIdAndIdempotencyKey(long accountId, UUID key);

  int countByAccountIdAndStatus(long accountId, OrderStatus status);

  Page<CustomerOrder> findByAccountId(long accountId, Pageable page);

  Page<CustomerOrder> findByStatus(OrderStatus status, Pageable page);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select o from CustomerOrder o where o.id = :id")
  Optional<CustomerOrder> lock(long id);

  /** Commandes à expirer, en sautant celles qu'une autre instance ou un paiement traite déjà. */
  @Query(value = """
      SELECT * FROM customer_order WHERE status = 'PENDING' AND expires_at <= :now
      ORDER BY id LIMIT 50 FOR UPDATE SKIP LOCKED""", nativeQuery = true)
  List<CustomerOrder> lockExpired(Instant now);
}
