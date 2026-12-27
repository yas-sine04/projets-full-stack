package fr.loupe;

import fr.loupe.account.Accounts;
import fr.loupe.library.Collections;
import fr.loupe.library.Documents;
import fr.loupe.library.Role;
import java.io.IOException;
import java.util.List;

/** Deux comptes et quelques documents, créés une seule fois si DEMO_DATA=true. */
final class DemoData {
  private static final String PASSWORD = "demo-loupe-2026";
  private static final List<String> LEASE = List.of("Bail_rue_Verte.pdf", "Etat_des_lieux.docx", "Avenant_2025.odt", "Reglement_copropriete.pdf");
  private static final List<String> HOUSE = List.of("Facture_eau.pdf", "Devis_fenetres.docx", "Notice_chaudiere.html", "Assurance_habitation.txt");

  private DemoData() {}

  static void create(Accounts accounts, Collections collections, Documents documents) throws IOException {
    Accounts.Account owner;
    try {
      owner = accounts.register("demo@demo.test", "Camille", PASSWORD);
    } catch (ApiException e) {
      return; // déjà créés
    }
    accounts.register("alex@demo.test", "Alex", PASSWORD);
    long lease = collections.create(owner.id(), "Location");
    long house = collections.create(owner.id(), "Maison");
    collections.setMember(lease, owner.id(), "alex@demo.test", Role.READER);
    for (var name : LEASE) add(documents, lease, owner.id(), name);
    for (var name : HOUSE) add(documents, house, owner.id(), name);
  }

  private static void add(Documents documents, long collection, long account, String name) throws IOException {
    try (var in = DemoData.class.getResourceAsStream("/demo/" + name)) {
      documents.add(collection, account, name, in);
    }
  }
}
