package fr.comptoir.catalog;

import fr.comptoir.web.ApiException;
import fr.comptoir.web.PageOf;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
class CatalogController {
  private static final int PAGE_SIZE = 24;

  record NewProduct(@Valid ProductForm product, @Min(0) @Max(1_000_000) int stock) {}

  record StockChange(@Min(-1_000_000) @Max(1_000_000) int delta) {}

  record Stock(int stock) {}

  private final ProductRepository products;
  private final TransactionOperations transactions;

  CatalogController(ProductRepository products, TransactionOperations transactions) {
    this.products = products;
    this.transactions = transactions;
  }

  @GetMapping("/products")
  PageOf<ProductView> list(@RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "0") int page) {
    return search(q, page, false);
  }

  /** État actuel des articles d'un panier ; ceux qui ne sont plus vendus sont absents. */
  @GetMapping("/products/by-id")
  List<ProductView> byId(@RequestParam List<Long> ids) {
    if (ids.size() > 100) throw new ApiException(HttpStatus.BAD_REQUEST, "BAD_REQUEST", "Requête invalide.");
    return products.findAllById(ids).stream().map(Product::view).filter(ProductView::active).toList();
  }

  @GetMapping("/admin/products")
  PageOf<ProductView> listAll(@RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "0") int page) {
    return search(q, page, true);
  }

  private PageOf<ProductView> search(String q, int page, boolean all) {
    // Les jokers saisis par l'utilisateur sont cherchés littéralement.
    var literal = q.strip().toLowerCase(Locale.ROOT).replaceAll("([!%_])", "!$1");
    var sort = Sort.by(Sort.Order.asc("name").ignoreCase(), Sort.Order.asc("id"));
    return PageOf.of(products.search("%" + literal + "%", all, PageRequest.of(Math.max(page, 0), PAGE_SIZE, sort)), Product::view);
  }

  @PostMapping("/admin/products")
  @ResponseStatus(HttpStatus.CREATED)
  ProductView create(@Valid @RequestBody NewProduct body) {
    return translating(() -> products.saveAndFlush(new Product(body.product(), body.stock()))).view();
  }

  @PutMapping("/admin/products/{id}")
  ProductView update(@PathVariable long id, @Valid @RequestBody ProductForm form) {
    return translating(() -> transactions.execute(status -> {
      var product = products.findById(id).orElseThrow(() -> ApiException.notFound("Article"));
      if (product.version() != form.version()) throw new OptimisticLockingFailureException("version " + form.version());
      product.update(form);
      return products.saveAndFlush(product);
    })).view();
  }

  @PostMapping("/admin/products/{id}/stock")
  @Transactional
  public Stock adjust(@PathVariable long id, @Valid @RequestBody StockChange change) {
    if (!products.existsById(id)) throw ApiException.notFound("Article");
    if (products.adjustStock(id, change.delta()) == 0) {
      throw ApiException.conflict("STOCK_TOO_LOW", "Le stock ne peut pas devenir négatif.");
    }
    return new Stock(products.stockOf(id));
  }

  private static Product translating(Supplier<Product> write) {
    try {
      return write.get();
    } catch (OptimisticLockingFailureException e) {
      throw ApiException.conflict("VERSION_CONFLICT", "Cette fiche a été modifiée entre-temps. Rechargez-la avant de recommencer.");
    } catch (DataIntegrityViolationException e) {
      throw ApiException.conflict("NAME_TAKEN", "Un article porte déjà ce nom.");
    }
  }
}
