package fr.comptoir.payment;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
class WebhookController {
  private final PaymentService payments;

  WebhookController(PaymentService payments) {
    this.payments = payments;
  }

  // Le corps est lu brut : la signature porte sur les octets exacts, avant toute interprétation.
  @PostMapping("/api/payments/webhook")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void receive(@RequestBody byte[] body, @RequestHeader(value = "Payment-Signature", required = false) String signature) {
    payments.receive(body, signature);
  }
}
