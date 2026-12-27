package fr.comptoir.payment;

import java.util.UUID;

record PaymentEvent(String id, String type, UUID reference, long amountCents) {
  static final String SUCCEEDED = "payment.succeeded";
  static final String FAILED = "payment.failed";
}
