package fr.comptoir.payment;

import fr.comptoir.ComptoirProperties;
import fr.comptoir.order.OrderRepository;
import fr.comptoir.order.OrderStatus;
import fr.comptoir.web.ApiException;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@Service
public class PaymentService {
  private static final Logger log = LoggerFactory.getLogger(PaymentService.class);

  private final PaymentRepository payments;
  private final OrderRepository orders;
  private final ComptoirProperties properties;
  private final JsonMapper json;
  private final Clock clock;

  PaymentService(PaymentRepository payments, OrderRepository orders, ComptoirProperties properties, JsonMapper json, Clock clock) {
    this.payments = payments;
    this.orders = orders;
    this.properties = properties;
    this.json = json;
    this.clock = clock;
  }

  /** Traite une notification du prestataire. Une répétition, même simultanée, est sans effet. */
  @Transactional
  public void receive(byte[] body, String signature) {
    if (!WebhookSignature.isValid(properties.webhookSecret(), body, signature, clock.instant())) {
      throw new ApiException(HttpStatus.UNAUTHORIZED, "BAD_SIGNATURE", "Signature invalide.");
    }
    var event = parse(body);
    var orderId = payments.orderIdOf(event.reference()).orElseThrow(() -> ApiException.notFound("Paiement"));
    // Le verrou départage le paiement et une expiration ou annulation survenant au même instant.
    var order = orders.lock(orderId).orElseThrow();
    var payment = payments.findByOrderId(orderId).orElseThrow();
    if (payments.recordEvent(event.id()) == 0) return;

    boolean settled = payment.status() == Payment.Status.SUCCEEDED || payment.status() == Payment.Status.REFUND_DUE;
    switch (event.type()) {
      case PaymentEvent.SUCCEEDED -> {
        if (settled) {
          log.error("Second encaissement signalé pour la commande {}", orderId);
        } else if (event.amountCents() != payment.amountCents()) {
          log.error("Commande {} : {} centimes encaissés au lieu de {}", orderId, event.amountCents(), payment.amountCents());
          payment.become(Payment.Status.REFUND_DUE);
        } else if (order.become(OrderStatus.PAID)) {
          payment.become(Payment.Status.SUCCEEDED);
        } else {
          log.warn("Commande {} payée après son état {} : à rembourser", orderId, order.status());
          payment.become(Payment.Status.REFUND_DUE);
        }
      }
      case PaymentEvent.FAILED -> {
        // Les événements peuvent arriver dans le désordre : un échec ancien n'efface pas une réussite.
        if (!settled) payment.become(Payment.Status.FAILED);
      }
      default -> log.info("Événement {} ignoré", event.type());
    }
  }

  private PaymentEvent parse(byte[] body) {
    try {
      var event = json.readValue(body, PaymentEvent.class);
      if (event != null && event.id() != null && event.type() != null && event.reference() != null) return event;
    } catch (JacksonException e) {
      log.debug("Webhook illisible", e);
    }
    throw new ApiException(HttpStatus.BAD_REQUEST, "BAD_REQUEST", "Événement illisible.");
  }
}
