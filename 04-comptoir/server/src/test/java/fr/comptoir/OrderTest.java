package fr.comptoir;

import static org.assertj.core.api.Assertions.assertThat;

import fr.comptoir.order.OrderService;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.stream.IntStream;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class OrderTest extends ApiTest {
  @Autowired OrderService orders;

  @Test
  void commandeReserveLeStockEtFigeLesPrix() {
    var client = customer();
    long a = product("Carnet", 1450, 10);
    long b = product("Crayon", 180, 10);
    var placed = client.order(UUID.randomUUID(), 1450 * 2 + 180 * 3, b, 3, a, 2);
    assertThat(placed.status()).isEqualTo(201);
    assertThat(placed.body().path("status").asString()).isEqualTo("PENDING");
    assertThat(stock(a)).isEqualTo(8);
    assertThat(stock(b)).isEqualTo(7);

    db.sql("UPDATE product SET price_cents = 9999, name = 'Renommé' WHERE id = ?").param(a).update();
    var seen = client.get("/api/orders/" + placed.body().path("id").asLong()).body();
    assertThat(seen.path("totalCents").asLong()).isEqualTo(3440);
    assertThat(seen.path("lines").get(0).path("productName").asString()).isEqualTo("Carnet");
  }

  @RepeatedTest(3)
  void neSurvendJamais() throws Exception {
    long rare = product("Édition limitée", 1000, 5);
    var buyers = IntStream.range(0, 30).mapToObj(i -> customer()).toList();
    List<Callable<Reply>> rush = buyers.stream().<Callable<Reply>>map(b -> () -> b.order(UUID.randomUUID(), 1000, rare, 1)).toList();
    var replies = together(rush);
    assertThat(replies.stream().filter(r -> r.status() == 201)).hasSize(5);
    assertThat(replies.stream().filter(r -> r.status() != 201)).hasSize(25).allMatch(r -> r.code().equals("OUT_OF_STOCK"));
    assertThat(stock(rare)).isZero();
  }

  @Test
  void rejouerLaMemeCleNeCommandeQuUneFois() throws Exception {
    var client = customer();
    long id = product("Carnet", 500, 10);
    var key = UUID.randomUUID();
    List<Callable<Reply>> clicks = IntStream.range(0, 10).<Callable<Reply>>mapToObj(i -> () -> client.order(key, 1000, id, 2)).toList();
    var replies = together(clicks);
    assertThat(replies).allMatch(r -> r.status() == 201);
    assertThat(replies.stream().map(r -> r.body().path("id").asLong()).distinct()).hasSize(1);
    assertThat(stock(id)).isEqualTo(8);
    assertThat(client.order(key, 500, id, 1).code()).isEqualTo("KEY_REUSED");
    // La clé est propre à chaque client.
    assertThat(customer().order(key, 500, id, 1).status()).isEqualTo(201);
  }

  @Test
  void toutOuRienQuandUnArticleManque() {
    var client = customer();
    long a = product("Carnet", 500, 10);
    long b = product("Encre", 900, 1);
    var refused = client.order(UUID.randomUUID(), 500 + 1800, a, 1, b, 2);
    assertThat(refused.status()).isEqualTo(409);
    assertThat(refused.body().path("details").toString()).isEqualTo("[{\"productId\":" + b + ",\"available\":1}]");
    assertThat(stock(a)).isEqualTo(10);
    assertThat(client.get("/api/orders").body().path("total").asInt()).isZero();
  }

  @Test
  void refuseUnTotalPerime() {
    var client = customer();
    long id = product("Carnet", 600, 10);
    assertThat(client.order(UUID.randomUUID(), 500, id, 1).code()).isEqualTo("PRICE_CHANGED");
    assertThat(stock(id)).isEqualTo(10);
  }

  @Test
  void refuseUnPanierInvalide() {
    var client = customer();
    long id = product("Carnet", 500, 1000);
    assertThat(client.order(UUID.randomUUID(), 0).status()).isEqualTo(400);
    assertThat(client.order(UUID.randomUUID(), 0, id, 0).status()).isEqualTo(400);
    assertThat(client.order(UUID.randomUUID(), -500, id, -1).status()).isEqualTo(400);
    assertThat(client.order(UUID.randomUUID(), 50000, id, 100).status()).isEqualTo(400);
    assertThat(client.order(UUID.randomUUID(), 1000, id, 1, id, 1).status()).isEqualTo(400);
    assertThat(client.order(UUID.randomUUID(), 500, 9999, 1).code()).isEqualTo("OUT_OF_STOCK");
    assertThat(client.post("/api/orders", java.util.Map.of("items", List.of(), "expectedTotalCents", 0)).status()).isEqualTo(400);
    assertThat(stock(id)).isEqualTo(1000);
  }

  @Test
  void limiteLesCommandesEnAttente() throws Exception {
    var client = customer();
    long id = product("Carnet", 500, 100);
    List<Callable<Reply>> many = IntStream.range(0, 12).<Callable<Reply>>mapToObj(i -> () -> client.order(UUID.randomUUID(), 500, id, 1)).toList();
    assertThat(together(many).stream().filter(r -> r.status() == 201)).hasSize(5);
    assertThat(stock(id)).isEqualTo(95);
  }

  @Test
  void annulerRendLeStockUneSeuleFois() throws Exception {
    var client = customer();
    long id = product("Carnet", 500, 10);
    long order = client.order(UUID.randomUUID(), 1500, id, 3).body().path("id").asLong();
    assertThat(customer().post("/api/orders/" + order + "/cancel", null).status()).isEqualTo(404);
    assertThat(customer().get("/api/orders/" + order).status()).isEqualTo(404);
    List<Callable<Reply>> clicks = IntStream.range(0, 8).<Callable<Reply>>mapToObj(i -> () -> client.post("/api/orders/" + order + "/cancel", null)).toList();
    assertThat(together(clicks).stream().filter(r -> r.status() == 200)).hasSize(1);
    assertThat(stock(id)).isEqualTo(10);
  }

  @Test
  void lExpirationRendLeStockMemeSurPlusieursInstances() throws Exception {
    long id = product("Carnet", 500, 200);
    var overdue = new ArrayList<Long>();
    for (int c = 0; c < 14; c++) {
      var client = customer();
      for (int i = 0; i < 5; i++) overdue.add(client.order(UUID.randomUUID(), 500, id, 1).body().path("id").asLong());
    }
    long fresh = customer().order(UUID.randomUUID(), 1000, id, 2).body().path("id").asLong();
    overdue.forEach(this::makeOverdue);

    // Quatre « instances » traitent les 70 commandes en même temps, par lots de 50.
    Callable<Integer> instance = () -> {
      int total = 0;
      int count;
      while ((count = orders.expireBatch()) > 0) total += count;
      return total;
    };
    var counts = together(List.of(instance, instance, instance, instance));
    assertThat(counts.stream().mapToInt(Integer::intValue).sum()).isEqualTo(70);
    assertThat(overdue).allMatch(o -> status(o).equals("EXPIRED"));
    assertThat(status(fresh)).isEqualTo("PENDING");
    assertThat(stock(id)).isEqualTo(198);
  }

  /** Paniers croisés, annulations et expirations simultanées : ni interblocage, ni stock perdu ou inventé. */
  @Test
  void leStockResteExactSousChargeCroisee() throws Exception {
    long a = product("A", 100, 1000);
    long b = product("B", 100, 1000);
    long c = product("C", 100, 1000);
    var work = new ArrayList<Callable<Integer>>();
    for (int i = 0; i < 16; i++) {
      var client = customer();
      var reversed = i % 2 == 0;
      work.add(() -> {
        int failures = 0;
        for (int n = 0; n < 8; n++) {
          var placed = reversed ? client.order(UUID.randomUUID(), 300, c, 1, b, 1, a, 1) : client.order(UUID.randomUUID(), 300, a, 1, b, 1, c, 1);
          if (placed.status() != 201) {
            failures++;
            continue;
          }
          long id = placed.body().path("id").asLong();
          if (n % 2 == 0) makeOverdue(id);
          else if (client.post("/api/orders/" + id + "/cancel", null).status() != 200) failures++;
          if (n % 2 == 0) orders.expireBatch();
        }
        return failures;
      });
    }
    assertThat(together(work)).containsOnly(0);
    while (orders.expireBatch() > 0) {}
    assertThat(List.of(stock(a), stock(b), stock(c))).containsOnly(1000);
  }
}
