package fr.folio.books;

import java.util.LinkedHashMap;
import java.util.Map;

/** Plan de comptes et journaux d'une comptabilité neuve : les plus courants d'une petite structure. */
public final class Chart {
  public static final String PROFIT = "120";
  public static final String LOSS = "129";
  public static final String OPENING_JOURNAL = "AN";
  public static final Map<String, String> ACCOUNTS = new LinkedHashMap<>();
  public static final Map<String, String> JOURNALS = new LinkedHashMap<>();

  static {
    var text = """
        101 Capital
        106 Réserves
        108 Compte de l'exploitant
        110 Report à nouveau (bénéfices)
        119 Report à nouveau (pertes)
        120 Résultat de l'exercice (bénéfice)
        129 Résultat de l'exercice (perte)
        164 Emprunts bancaires
        205 Logiciels
        2154 Matériel et outillage
        2183 Matériel informatique
        2184 Mobilier
        2805 Amortissement des logiciels
        28154 Amortissement du matériel et outillage
        28183 Amortissement du matériel informatique
        28184 Amortissement du mobilier
        310 Stock de matières premières
        370 Stock de marchandises
        401 Fournisseurs
        404 Fournisseurs d'immobilisations
        411 Clients
        421 Personnel, rémunérations dues
        431 Sécurité sociale
        444 État, impôt sur les bénéfices
        44551 TVA à payer
        44562 TVA déductible sur immobilisations
        44566 TVA déductible
        44567 Crédit de TVA à reporter
        44571 TVA collectée
        447 Autres impôts et taxes
        455 Comptes courants d'associés
        467 Autres débiteurs et créditeurs
        471 Compte d'attente
        486 Charges constatées d'avance
        487 Produits constatés d'avance
        512 Banque
        530 Caisse
        580 Virements internes
        601 Achats de matières premières
        6061 Eau et énergie
        6063 Petit équipement
        6064 Fournitures de bureau
        607 Achats de marchandises
        611 Sous-traitance
        613 Locations
        615 Entretien et réparations
        616 Assurances
        6226 Honoraires
        623 Publicité
        624 Transports
        625 Déplacements et réceptions
        626 Poste et télécommunications
        627 Services bancaires
        628 Cotisations et divers
        635 Impôts et taxes
        641 Salaires
        645 Charges sociales
        651 Redevances et licences
        661 Intérêts des emprunts
        671 Charges exceptionnelles
        681 Dotations aux amortissements
        695 Impôt sur les bénéfices
        701 Ventes de produits finis
        706 Prestations de services
        707 Ventes de marchandises
        708 Produits des activités annexes
        740 Subventions
        756 Cotisations reçues
        758 Dons et produits divers
        768 Produits financiers
        771 Produits exceptionnels
        """;
    for (var row : text.lines().toList()) ACCOUNTS.put(row.substring(0, row.indexOf(' ')), row.substring(row.indexOf(' ') + 1));
    JOURNALS.put("AC", "Achats");
    JOURNALS.put("VE", "Ventes");
    JOURNALS.put("BQ", "Banque");
    JOURNALS.put("OD", "Opérations diverses");
    JOURNALS.put(OPENING_JOURNAL, "À-nouveaux");
  }

  private Chart() {}
}
