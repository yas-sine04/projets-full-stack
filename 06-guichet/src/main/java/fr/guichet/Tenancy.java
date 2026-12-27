package fr.guichet;

import java.util.function.Supplier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Ouvre une transaction au nom d'une organisation. PostgreSQL n'y montre que les lignes de celle-ci : une requête
 * qui oublierait de filtrer ne peut donc rien divulguer. L'annonce disparaît avec la transaction.
 */
@Component
public class Tenancy {
  private final TransactionTemplate transactions;
  private final JdbcClient db;

  Tenancy(PlatformTransactionManager manager, JdbcClient db) {
    this.transactions = new TransactionTemplate(manager);
    this.db = db;
  }

  public <T> T in(long orgId, Supplier<T> work) {
    return transactions.execute(status -> {
      db.sql("SELECT set_config('app.org_id', ?, true)").param(Long.toString(orgId)).query(String.class).single();
      return work.get();
    });
  }

  public void run(long orgId, Runnable work) {
    in(orgId, () -> {
      work.run();
      return null;
    });
  }
}
