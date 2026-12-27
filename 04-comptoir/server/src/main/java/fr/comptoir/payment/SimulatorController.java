package fr.comptoir.payment;

import fr.comptoir.ComptoirProperties;
import fr.comptoir.account.CurrentUser;
import fr.comptoir.order.OrderRepository;
import fr.comptoir.web.ApiException;
import java.time.Clock;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

/**
 * Joue le rôle du prestataire de paiement pour la démonstration et les tests. Il produit une vraie notification
 * signée, traitée par le même code qu'en production. Absent si comptoir.payment-simulator vaut false.
 */
@RestController
@ConditionalOnBooleanProperty("comptoir.payment-simulator")
class SimulatorController {
  record Outcome(boolean success) {}

  private final PaymentService service;
  private final PaymentRepository payments;
  private final OrderRepository orders;
  private final ComptoirProperties properties;
  private final JsonMapper json;
  private final Clock clock;

  SimulatorController(PaymentService service, PaymentRepository payments, OrderRepository orders,
      ComptoirProperties properties, JsonMapper json, Clock clock) {
    this.service = service;
    this.payments = payments;
    this.orders = orders;
    this.properties = properties;
    this.json = json;
    this.clock = clock;
  }

  @PostMapping("/api/simulator/orders/{orderId}/payment")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void pay(@AuthenticationPrincipal CurrentUser user, @PathVariable long orderId, @RequestBody Outcome outcome) {
    orders.findById(orderId).filter(o -> o.accountId() == user.id()).orElseThrow(() -> ApiException.notFound("Commande"));
    var payment = payments.findByOrderId(orderId).orElseThrow();
    var type = outcome.success() ? PaymentEvent.SUCCEEDED : PaymentEvent.FAILED;
    var body = json.writeValueAsBytes(new PaymentEvent("sim_" + UUID.randomUUID(), type, payment.reference(), payment.amountCents()));
    service.receive(body, WebhookSignature.sign(properties.webhookSecret(), body, clock.instant()));
  }
}
