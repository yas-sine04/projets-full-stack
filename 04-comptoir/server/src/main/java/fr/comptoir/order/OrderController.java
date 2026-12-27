package fr.comptoir.order;

import fr.comptoir.account.CurrentUser;
import fr.comptoir.payment.Payment;
import fr.comptoir.payment.PaymentRepository;
import fr.comptoir.web.ApiException;
import fr.comptoir.web.PageOf;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
class OrderController {
  record Item(long productId, @Min(value = 1, message = "Quantité invalide.") @Max(value = 99, message = "Au plus 99 par article.") int quantity) {}

  record Checkout(@NotEmpty(message = "Le panier est vide.") @Size(max = 50, message = "Le panier contient trop d'articles.") List<@Valid Item> items, long expectedTotalCents) {}

  record OrderView(long id, OrderStatus status, long totalCents, Instant createdAt, Instant expiresAt, List<OrderLine> lines,
      UUID paymentReference, Payment.Status paymentStatus) {}

  private final OrderService service;
  private final OrderRepository orders;
  private final PaymentRepository payments;
  private final TransactionOperations transactions;

  OrderController(OrderService service, OrderRepository orders, PaymentRepository payments, TransactionOperations transactions) {
    this.service = service;
    this.orders = orders;
    this.payments = payments;
    this.transactions = transactions;
  }

  @PostMapping("/orders")
  @ResponseStatus(HttpStatus.CREATED)
  OrderView place(@AuthenticationPrincipal CurrentUser user, @RequestHeader("Idempotency-Key") UUID key, @Valid @RequestBody Checkout body) {
    var quantities = new TreeMap<Long, Integer>();
    for (var item : body.items()) {
      if (quantities.put(item.productId(), item.quantity()) != null) {
        throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_INPUT", "Un article figure deux fois dans le panier.");
      }
    }
    return one(user, service.place(user.id(), key, quantities, body.expectedTotalCents()).id());
  }

  @GetMapping("/orders")
  PageOf<OrderView> mine(@AuthenticationPrincipal CurrentUser user, @RequestParam(defaultValue = "0") int page) {
    return views(() -> orders.findByAccountId(user.id(), newest(page)));
  }

  @GetMapping("/orders/{id}")
  OrderView one(@AuthenticationPrincipal CurrentUser user, @PathVariable long id) {
    return transactions.execute(t -> {
      var order = orders.findById(id).filter(o -> o.accountId() == user.id()).orElseThrow(() -> ApiException.notFound("Commande"));
      return view(order, payments.findByOrderId(id).orElseThrow());
    });
  }

  @PostMapping("/orders/{id}/cancel")
  OrderView cancel(@AuthenticationPrincipal CurrentUser user, @PathVariable long id) {
    service.cancel(user.id(), id);
    return one(user, id);
  }

  @GetMapping("/admin/orders")
  PageOf<OrderView> all(@RequestParam OrderStatus status, @RequestParam(defaultValue = "0") int page) {
    return views(() -> orders.findByStatus(status, newest(page)));
  }

  @PostMapping("/admin/orders/{id}/ship")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void ship(@PathVariable long id) {
    service.ship(id);
  }

  private static PageRequest newest(int page) {
    return PageRequest.of(Math.max(page, 0), 20, Sort.by("id").descending());
  }

  private PageOf<OrderView> views(Supplier<Page<CustomerOrder>> load) {
    return transactions.execute(t -> {
      var page = load.get();
      Map<Long, Payment> byOrder = payments.findByOrderIdIn(page.map(CustomerOrder::id).getContent()).stream()
          .collect(Collectors.toMap(Payment::orderId, Function.identity()));
      return PageOf.of(page, o -> view(o, byOrder.get(o.id())));
    });
  }

  private static OrderView view(CustomerOrder o, Payment p) {
    return new OrderView(o.id(), o.status(), o.totalCents(), o.createdAt(), o.expiresAt(), o.lines(), p.reference(), p.status());
  }
}
