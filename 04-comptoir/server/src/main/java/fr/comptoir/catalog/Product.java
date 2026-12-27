package fr.comptoir.catalog;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Version;

@Entity
public class Product {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  private String name;
  private String category;
  private String description;
  private long priceCents;

  /**
   * Jamais écrit par Hibernate après la création : seules les requêtes atomiques de ProductRepository le
   * modifient. Sans cela, enregistrer une fiche écraserait les ventes survenues depuis sa lecture.
   */
  @Column(updatable = false)
  private int stock;

  private boolean active;
  @Version private long version;

  protected Product() {}

  Product(ProductForm form, int stock) {
    this.stock = stock;
    update(form);
  }

  void update(ProductForm form) {
    name = form.name().strip();
    category = form.category().strip();
    description = form.description().strip();
    priceCents = form.priceCents();
    active = form.active();
  }

  public Long id() {
    return id;
  }

  public String name() {
    return name;
  }

  public long priceCents() {
    return priceCents;
  }

  /** Quantité qu'un client peut commander. */
  public int availableForSale() {
    return active ? stock : 0;
  }

  long version() {
    return version;
  }

  ProductView view() {
    return new ProductView(id, name, category, description, priceCents, stock, active, version);
  }
}
