package fr.comptoir.payment;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface PaymentRepository extends JpaRepository<Payment, Long> {
  Optional<Payment> findByOrderId(long orderId);

  List<Payment> findByOrderIdIn(Collection<Long> orderIds);

  /** Lu sans charger l'entité : elle ne doit l'être qu'une fois la commande verrouillée. */
  @Query("select p.orderId from Payment p where p.reference = :reference")
  Optional<Long> orderIdOf(UUID reference);

  /** Renvoie 0 si l'événement a déjà été traité. */
  @Modifying
  @Query(value = "INSERT INTO payment_event (id) VALUES (:id) ON CONFLICT DO NOTHING", nativeQuery = true)
  int recordEvent(String id);
}
