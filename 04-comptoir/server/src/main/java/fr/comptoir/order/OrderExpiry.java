package fr.comptoir.order;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Rend périodiquement le stock des commandes impayées. Peut tourner sur plusieurs instances à la fois. */
@Component
class OrderExpiry {
  private static final Logger log = LoggerFactory.getLogger(OrderExpiry.class);
  private final OrderService orders;

  OrderExpiry(OrderService orders) {
    this.orders = orders;
  }

  @Scheduled(fixedDelayString = "${comptoir.expiry-check}")
  void run() {
    int count;
    while ((count = orders.expireBatch()) > 0) log.info("{} commande(s) expirée(s)", count);
  }
}
