package fr.carreau;

import fr.carreau.account.Accounts;
import fr.carreau.book.Books;
import fr.carreau.book.Role;
import fr.carreau.engine.Ref;
import java.util.LinkedHashMap;

/** Deux comptes et un budget partagé, créés une seule fois si DEMO_DATA=true. */
final class DemoData {
  private static final String PASSWORD = "demo-carreau-2026";
  private static final String[][] BUDGET = {
    {"Poste", "Prévu", "Dépensé", "Reste", "État"},
    {"Location de la salle", "850", "850", "=B2-C2", "=SI(D2<0;\"Dépassé\";\"OK\")"},
    {"Traiteur", "1 400", "1 520,50", "=B3-C3", "=SI(D3<0;\"Dépassé\";\"OK\")"},
    {"Musique", "300", "250", "=B4-C4", "=SI(D4<0;\"Dépassé\";\"OK\")"},
    {"Décoration", "180", "96,40", "=B5-C5", "=SI(D5<0;\"Dépassé\";\"OK\")"},
    {},
    {"Total", "=SOMME(B2:B5)", "=SOMME(C2:C5)", "=B7-C7", "=NB.SI(E2:E5;\"Dépassé\")&\" poste dépassé\""},
    {"Part dépensée", "", "=ARRONDI(C7/B7*100;1)&\" %\""},
  };

  private DemoData() {}

  static void create(Accounts accounts, Books books) {
    Accounts.Account owner;
    try {
      owner = accounts.register("demo@demo.test", "Camille", PASSWORD);
    } catch (ApiException e) {
      return; // déjà créés
    }
    var colleague = accounts.register("alex@demo.test", "Alex", PASSWORD);
    var inputs = new LinkedHashMap<Ref, String>();
    for (int r = 0; r < BUDGET.length; r++) {
      for (int c = 0; c < BUDGET[r].length; c++) if (!BUDGET[r][c].isEmpty()) inputs.put(new Ref(r, c), BUDGET[r][c]);
    }
    long id = books.create(owner.id(), "Budget de la fête", inputs);
    books.join(books.share(id, owner.id(), Role.EDITOR), colleague.id());
  }
}
