package fr.comptoir.order;

import fr.comptoir.ComptoirProperties;
import fr.comptoir.account.AccountRepository;
import fr.comptoir.catalog.ProductRepository;
import fr.comptoir.catalog.Product;
import fr.comptoir.payment.Payment;
import fr.comptoir.payment.PaymentRepository;
import fr.comptoir.web.ApiException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Commandes et réservation du stock.
 *
 * <p>Les verrous sont toujours pris dans le même ordre (compte ou commande, puis articles par identifiant
 * croissant), ce qui exclut les interblocages.
 */
@Service
public class OrderService {
  static final int MAX_PENDING = 5;

  record Shortage(long productId, int available) {}

  private final OrderRepository orders;
  private final ProductRepository products;
  private final AccountRepository accounts;
  private final PaymentRepository payments;
  private final ComptoirProperties properties;
  private final Clock clock;

  OrderService(OrderRepository orders, ProductRepository products, AccountRepository accounts, PaymentRepository payments,
      ComptoirProperties properties, Clock clock) {
    this.orders = orders;
    this.products = products;
    this.accounts = accounts;
    this.payments = payments;
    this.properties = properties;
    this.clock = clock;
  }

  /**
   * Passe une commande et réserve son stock. Rejouer la même clé renvoie la commande déjà créée : un double
   * clic ou une reprise après coupure ne commande jamais deux fois.
   */
  @Transactional
  public CustomerOrder place(long accountId, UUID key, SortedMap<Long, Integer> quantities, long expectedTotalCents) {
    accounts.lock(accountId).orElseThrow(() -> ApiException.notFound("Compte"));
    var existing = orders.findByAccountIdAndIdempotencyKey(accountId, key);
    if (existing.isPresent()) {
      if (existing.get().quantities().equals(quantities)) return existing.get();
      throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "KEY_REUSED", "Cette commande a déjà été passée avec un autre contenu.");
    }
    if (orders.countByAccountIdAndStatus(accountId, OrderStatus.PENDING) >= MAX_PENDING) {
      throw ApiException.conflict("TOO_MANY_PENDING", "Payez ou annulez d'abord vos commandes en attente.");
    }

    var missing = new ArrayList<Long>();
    quantities.forEach((id, quantity) -> {
      if (products.reserve(id, quantity) == 0) missing.add(id);
    });
    // Lus après la réservation, donc sur des lignes verrouillées : ni le nom ni le prix ne peuvent plus changer.
    Map<Long, Product> found = products.findAllById(quantities.keySet()).stream().collect(Collectors.toMap(Product::id, Function.identity()));
    if (!missing.isEmpty()) {
      var details = missing.stream()
          .map(id -> new Shortage(id, found.containsKey(id) ? found.get(id).availableForSale() : 0))
          .toList();
      throw new ApiException(HttpStatus.CONFLICT, "OUT_OF_STOCK", "Certains articles ne sont plus disponibles en quantité suffisante.", details);
    }
    List<OrderLine> lines = quantities.entrySet().stream()
        .map(e -> new OrderLine(e.getKey(), found.get(e.getKey()).name(), found.get(e.getKey()).priceCents(), e.getValue()))
        .toList();
    var order = new CustomerOrder(accountId, key, lines, clock.instant(), properties.paymentWindow());
    if (order.totalCents() != expectedTotalCents) {
      throw ApiException.conflict("PRICE_CHANGED", "Un prix a changé depuis l'affichage de votre panier. Vérifiez le nouveau total.");
    }
    orders.saveAndFlush(order);
    payments.save(new Payment(order.id(), order.totalCents()));
    return order;
  }

  @Transactional
  public void cancel(long accountId, long orderId) {
    var order = orders.lock(orderId).filter(o -> o.accountId() == accountId).orElseThrow(() -> ApiException.notFound("Commande"));
    if (!order.become(OrderStatus.CANCELLED)) {
      throw ApiException.conflict("BAD_STATUS", "Cette commande ne peut plus être annulée.");
    }
    release(order);
  }

  @Transactional
  public void ship(long orderId) {
    var order = orders.lock(orderId).orElseThrow(() -> ApiException.notFound("Commande"));
    if (!order.become(OrderStatus.SHIPPED)) {
      throw ApiException.conflict("BAD_STATUS", "Seule une commande payée peut être expédiée.");
    }
  }

  /** Expire un lot de commandes impayées et rend leur stock. Renvoie le nombre de commandes traitées. */
  @Transactional
  public int expireBatch() {
    var expired = orders.lockExpired(clock.instant());
    // Tous les articles du lot en une fois, triés, pour respecter l'ordre des verrous d'une commande à l'autre.
    var returned = new TreeMap<Long, Integer>();
    for (var order : expired) {
      order.become(OrderStatus.EXPIRED);
      order.quantities().forEach((id, quantity) -> returned.merge(id, quantity, Integer::sum));
    }
    returned.forEach(products::adjustStock);
    return expired.size();
  }

  private void release(CustomerOrder order) {
    order.quantities().forEach(products::adjustStock);
  }
}
