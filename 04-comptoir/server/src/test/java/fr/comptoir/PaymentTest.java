package fr.comptoir;

import static org.assertj.core.api.Assertions.assertThat;

import fr.comptoir.order.OrderService;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.stream.IntStream;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.RepetitionInfo;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class PaymentTest extends ApiTest {
  private static final String SECRET = "secret-de-test-suffisamment-long";
  @Autowired OrderService orders;

  record Pending(Browser client, long id, String reference, long total) {}

  private Pending pending(long product) {
    var client = customer();
    var body = client.order(UUID.randomUUID(), 1000, product, 2).body();
    return new Pending(client, body.path("id").asLong(), body.path("paymentReference").asString(), 1000);
  }

  /** Prestataire de paiement : ni session ni CSRF, seulement la signature. */
  private Reply notify(String event, String type, String reference, long amount) {
    var body = json.writeValueAsBytes(Map.of("id", event, "type", type, "reference", reference, "amountCents", amount));
    return deliver(body, sign(body, SECRET));
  }

  private Reply deliver(byte[] body, String signature) {
    return new Browser().send("POST", "/api/payments/webhook", body, Map.of("Payment-Signature", signature));
  }

  private static String sign(byte[] body, String secret) {
    try {
      var mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(secret.getBytes(), "HmacSHA256"));
      long t = Instant.now().getEpochSecond();
      mac.update((t + ".").getBytes());
      return "t=" + t + ",v1=" + HexFormat.of().formatHex(mac.doFinal(body));
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private String paymentStatus(long order) {
    return db.sql("SELECT status FROM payment WHERE order_id = ?").param(order).query(String.class).single();
  }

  @Test
  void unPaiementValideLaCommandePuisLAdminLExpedie() {
    long product = product("Carnet", 500, 10);
    var order = pending(product);
    var admin = admin();
    assertThat(admin.post("/api/admin/orders/" + order.id() + "/ship", null).code()).isEqualTo("BAD_STATUS");
    assertThat(notify("evt_1", "payment.succeeded", order.reference(), 1000).status()).isEqualTo(204);
    assertThat(status(order.id())).isEqualTo("PAID");
    assertThat(admin.get("/api/admin/orders?status=PAID").body().path("total").asInt()).isEqualTo(1);
    assertThat(order.client().post("/api/orders/" + order.id() + "/cancel", null).code()).isEqualTo("BAD_STATUS");
    assertThat(admin.post("/api/admin/orders/" + order.id() + "/ship", null).status()).isEqualTo(204);
    assertThat(status(order.id())).isEqualTo("SHIPPED");
    assertThat(stock(product)).isEqualTo(8);
  }

  @Test
  void refuseUneNotificationNonSignee() {
    var order = pending(product("Carnet", 500, 10));
    var body = json.writeValueAsBytes(Map.of("id", "e", "type", "payment.succeeded", "reference", order.reference(), "amountCents", 1000));
    assertThat(deliver(body, sign(body, "mauvais-secret")).code()).isEqualTo("BAD_SIGNATURE");
    assertThat(new Browser().send("POST", "/api/payments/webhook", body, Map.of()).status()).isEqualTo(401);
    var junk = "pas du json".getBytes();
    assertThat(deliver(junk, sign(junk, SECRET)).status()).isEqualTo(400);
    assertThat(notify("e", "payment.succeeded", UUID.randomUUID().toString(), 1000).status()).isEqualTo(404);
    assertThat(status(order.id())).isEqualTo("PENDING");
  }

  @Test
  void uneNotificationRepeteeNAgitQuUneFois() throws Exception {
    var order = pending(product("Carnet", 500, 10));
    List<Callable<Reply>> copies = IntStream.range(0, 10).<Callable<Reply>>mapToObj(i -> () -> notify("evt_dup", "payment.succeeded", order.reference(), 1000)).toList();
    assertThat(together(copies)).allMatch(r -> r.status() == 204);
    assertThat(paymentStatus(order.id())).isEqualTo("SUCCEEDED");
    assertThat(db.sql("SELECT count(*) FROM payment_event").query(Integer.class).single()).isEqualTo(1);
  }

  @Test
  void unEchecPermetDeRessayerEtUnEchecTardifNEffaceRien() {
    var order = pending(product("Carnet", 500, 10));
    notify("evt_1", "payment.failed", order.reference(), 1000);
    assertThat(paymentStatus(order.id())).isEqualTo("FAILED");
    assertThat(status(order.id())).isEqualTo("PENDING");
    notify("evt_3", "payment.succeeded", order.reference(), 1000);
    notify("evt_2", "payment.failed", order.reference(), 1000);
    assertThat(paymentStatus(order.id())).isEqualTo("SUCCEEDED");
    assertThat(status(order.id())).isEqualTo("PAID");
  }

  @Test
  void unMontantInattenduNeValidePasLaCommande() {
    var order = pending(product("Carnet", 500, 10));
    notify("evt_1", "payment.succeeded", order.reference(), 1);
    assertThat(status(order.id())).isEqualTo("PENDING");
    assertThat(paymentStatus(order.id())).isEqualTo("REFUND_DUE");
  }

  /** L'expiration démarre un peu plus tard à chaque répétition, pour que chacun des deux camps gagne parfois. */
  @RepeatedTest(8)
  void paiementContreExpirationAuMemeInstant(RepetitionInfo repetition) throws Exception {
    long product = product("Carnet", 500, 100);
    var all = IntStream.range(0, 10).mapToObj(i -> pending(product)).toList();
    all.forEach(o -> makeOverdue(o.id()));
    var actions = new ArrayList<Callable<Integer>>();
    all.forEach(o -> actions.add(() -> notify("evt_" + o.id(), "payment.succeeded", o.reference(), 1000).status()));
    for (int i = 0; i < 3; i++) actions.add(() -> {
      Thread.sleep(3L * (repetition.getCurrentRepetition() - 1));
      return orders.expireBatch();
    });
    together(actions);
    while (orders.expireBatch() > 0) {}

    int paid = 0;
    for (var o : all) {
      // Deux issues possibles seulement, toujours cohérentes entre commande et paiement.
      if (status(o.id()).equals("PAID")) {
        paid++;
        assertThat(paymentStatus(o.id())).isEqualTo("SUCCEEDED");
      } else {
        assertThat(status(o.id())).isEqualTo("EXPIRED");
        assertThat(paymentStatus(o.id())).isEqualTo("REFUND_DUE");
      }
    }
    assertThat(stock(product)).isEqualTo(100 - 2 * paid);
  }

  @Test
  void leSimulateurPasseParLeMemeCheminEtRespecteLeProprietaire() {
    var order = pending(product("Carnet", 500, 10));
    assertThat(customer().post("/api/simulator/orders/" + order.id() + "/payment", Map.of("success", true)).status()).isEqualTo(404);
    assertThat(order.client().post("/api/simulator/orders/" + order.id() + "/payment", Map.of("success", true)).status()).isEqualTo(204);
    assertThat(status(order.id())).isEqualTo("PAID");
  }
}
