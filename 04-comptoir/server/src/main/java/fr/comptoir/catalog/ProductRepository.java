package fr.comptoir.catalog;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface ProductRepository extends JpaRepository<Product, Long> {

  @Query("""
      select p from Product p where (p.active or :all = true)
        and (lower(p.name) like :pattern escape '!' or lower(p.category) like :pattern escape '!')""")
  Page<Product> search(String pattern, boolean all, Pageable page);

  /** Réserve en une seule instruction ; renvoie 0 si le stock ne suffit pas. */
  @Modifying
  @Query("update Product p set p.stock = p.stock - :quantity where p.id = :id and p.active and p.stock >= :quantity")
  int reserve(long id, int quantity);

  @Modifying
  @Query("update Product p set p.stock = p.stock + :delta where p.id = :id and p.stock + :delta between 0 and 1000000")
  int adjustStock(long id, int delta);

  @Query("select p.stock from Product p where p.id = :id")
  Integer stockOf(long id);
}
