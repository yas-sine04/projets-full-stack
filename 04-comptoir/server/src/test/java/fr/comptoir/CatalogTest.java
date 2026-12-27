package fr.comptoir;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class CatalogTest extends ApiTest {
  private static Map<String, Object> form(String name, long price, boolean active, long version) {
    return new HashMap<>(Map.of("name", name, "category", "Papier", "description", "", "priceCents", price, "active", active, "version", version));
  }

  @Test
  void rechercheEtPagine() {
    for (int i = 0; i < 30; i++) product("Carnet %02d".formatted(i), 100, 1);
    product("100% coton", 100, 1);
    var browser = visitor();
    var first = browser.get("/api/products").body();
    assertThat(first.path("items").size()).isEqualTo(24);
    assertThat(first.path("total").asInt()).isEqualTo(31);
    assertThat(browser.get("/api/products?page=1").body().path("items").size()).isEqualTo(7);
    assertThat(browser.get("/api/products?q=CARNET%200").body().path("total").asInt()).isEqualTo(10);
    // « % » est un caractère ordinaire, pas un joker.
    assertThat(browser.get("/api/products?q=%25").body().path("total").asInt()).isEqualTo(1);
    assertThat(browser.get("/api/products?page=-1").status()).isEqualTo(200);
  }

  @Test
  void unArticleRetireDisparaitDuCatalogueEtNeSeCommandePlus() {
    var admin = admin();
    var created = admin.post("/api/admin/products", Map.of("product", form("Buvard", 300, true, 0), "stock", 4));
    assertThat(created.status()).isEqualTo(201);
    long id = created.body().path("id").asLong();
    assertThat(admin.send("PUT", "/api/admin/products/" + id, form("Buvard", 300, false, 0), Map.of()).status()).isEqualTo(200);

    assertThat(visitor().get("/api/products").body().path("total").asInt()).isZero();
    assertThat(visitor().get("/api/products/by-id?ids=" + id).body().size()).isZero();
    assertThat(admin.get("/api/admin/products").body().path("total").asInt()).isEqualTo(1);
    var refused = customer().order(UUID.randomUUID(), 300, id, 1);
    assertThat(refused.code()).isEqualTo("OUT_OF_STOCK");
    assertThat(refused.body().path("details").get(0).path("available").asInt()).isZero();
  }

  @Test
  void refuseUneFichePerimeeOuUnNomDejaPris() {
    var admin = admin();
    long id = product("Encre", 900, 3);
    product("Plume", 100, 1);
    assertThat(admin.send("PUT", "/api/admin/products/" + id, form("Encre noire", 950, true, 0), Map.of()).body().path("version").asInt()).isEqualTo(1);
    assertThat(admin.send("PUT", "/api/admin/products/" + id, form("Encre bleue", 1, true, 0), Map.of()).code()).isEqualTo("VERSION_CONFLICT");
    assertThat(admin.send("PUT", "/api/admin/products/" + id, form("PLUME", 950, true, 1), Map.of()).code()).isEqualTo("NAME_TAKEN");
    assertThat(admin.send("PUT", "/api/admin/products/999", form("X", 1, true, 0), Map.of()).status()).isEqualTo(404);
    assertThat(admin.post("/api/admin/products", Map.of("product", form("Y", 0, true, 0), "stock", 1)).status()).isEqualTo(400);
  }

  @Test
  void ajusteLeStockSansPerdreDeMouvement() throws Exception {
    var admin = admin();
    long id = product("Gomme", 100, 10);
    List<Callable<Reply>> changes = IntStream.range(0, 20).<Callable<Reply>>mapToObj(i -> () -> admin.post("/api/admin/products/" + id + "/stock", Map.of("delta", 1))).toList();
    assertThat(together(changes)).allMatch(r -> r.status() == 200);
    assertThat(stock(id)).isEqualTo(30);
    assertThat(admin.post("/api/admin/products/" + id + "/stock", Map.of("delta", -31)).code()).isEqualTo("STOCK_TOO_LOW");
    assertThat(stock(id)).isEqualTo(30);
  }

  @Test
  void modifierUneFicheNEcraseJamaisLesVentesSimultanees() throws Exception {
    var admin = admin();
    long id = product("Carnet", 500, 100);
    var buyers = IntStream.range(0, 10).mapToObj(i -> customer()).toList();
    var actions = new java.util.ArrayList<Callable<Reply>>();
    buyers.forEach(b -> actions.add(() -> b.order(UUID.randomUUID(), 500, id, 1)));
    actions.add(() -> {
      Reply last = null;
      for (int version = 0; version < 10; version++) last = admin.send("PUT", "/api/admin/products/" + id, form("Carnet " + version, 500, true, version), Map.of());
      return last;
    });
    assertThat(together(actions)).allMatch(r -> r.status() < 300);
    assertThat(stock(id)).isEqualTo(90);
  }
}
