package fr.sesame;

import fr.sesame.account.AdminResource;
import fr.sesame.account.AdminResource.Application;
import fr.sesame.account.Users;
import java.util.List;

/** Une petite entreprise imaginaire. Ne fait rien si des comptes existent déjà. */
final class Demo {
  static final String PASSWORD = "demo-sesame-2026";

  private Demo() {}

  static void fill(Core core) {
    core.db().useTransaction(h -> {
      h.execute("SELECT pg_advisory_xact_lock(7214)");
      if (h.createQuery("SELECT EXISTS (SELECT 1 FROM users WHERE email = 'demo@demo.test')").mapTo(boolean.class).one()) return;
      for (String g : List.of("Rédaction", "Comptabilité")) h.createUpdate("INSERT INTO groups (id, name) VALUES (gen_random_uuid(), :name) ON CONFLICT DO NOTHING").bind("name", g).execute();
      Users.create(h, core, "demo@demo.test", "Camille Demo", PASSWORD, true);
      Users.create(h, core, "alix@demo.test", "Alix Perrin", PASSWORD, false);
      Users.create(h, core, "sacha@demo.test", "Sacha Morel", null, false);
      h.execute("INSERT INTO members (group_id, user_id) SELECT g.id, u.id FROM groups g, users u WHERE (g.name = 'Rédaction' AND u.email IN ('demo@demo.test', 'alix@demo.test')) OR (g.name = 'Comptabilité' AND u.email = 'demo@demo.test') ON CONFLICT DO NOTHING");
      AdminResource.saveClient(h, core, "journal", "demo-journal-secret", new Application("Journal interne", true, List.of("http://localhost:9000/retour"), List.of("http://localhost:9000/"), "http://localhost:9000/deconnexion-sesame", null, false, false, false, false, true, List.of()));
      AdminResource.saveClient(h, core, "notes-de-frais", "demo-notes-secret", new Application("Notes de frais", true, List.of("http://localhost:9000/notes/retour"), List.of(), null, null, false, false, true, true, false, List.of("Comptabilité")));
      AdminResource.saveClient(h, core, "terminal", null, new Application("Outil en ligne de commande", false, List.of("http://127.0.0.1/retour"), List.of(), null, null, false, true, false, false, true, List.of()));
    });
  }
}
