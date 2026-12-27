package fr.comptoir;

import fr.comptoir.account.AccountService;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/** Premier administrateur, et catalogue de démonstration si on le demande sur une base vide. */
@Component
class StartupData implements ApplicationRunner {
  static final String DEMO_PASSWORD = "demo-comptoir-2026";

  private final ComptoirProperties properties;
  private final AccountService accounts;
  private final JdbcClient db;

  StartupData(ComptoirProperties properties, AccountService accounts, JdbcClient db) {
    this.properties = properties;
    this.accounts = accounts;
    this.db = db;
  }

  @Override
  public void run(ApplicationArguments args) {
    if (StringUtils.hasText(properties.adminEmail()) && !accounts.hasAdmin()) {
      if (properties.adminPassword() == null || properties.adminPassword().length() < 10) {
        throw new IllegalStateException("ADMIN_PASSWORD doit contenir au moins 10 caractères.");
      }
      accounts.create(properties.adminEmail(), "Administration", properties.adminPassword(), true);
    }
    if (properties.demoData() && db.sql("SELECT count(*) FROM product").query(Long.class).single() == 0) {
      if (!accounts.hasAdmin()) accounts.create("admin@demo.test", "Camille", DEMO_PASSWORD, true);
      accounts.create("client@demo.test", "Alex", DEMO_PASSWORD, false);
      db.sql("""
          INSERT INTO product (name, category, description, price_cents, stock, active, version) VALUES
          ('Carnet cousu A5', 'Carnets', '144 pages lignées, papier ivoire 90 g, dos toilé.', 1450, 40, true, 0),
          ('Carnet de poche', 'Carnets', '64 pages unies, couverture souple, tient dans une veste.', 690, 85, true, 0),
          ('Stylo plume bleu nuit', 'Écriture', 'Plume acier fine, livré avec deux cartouches.', 3200, 12, true, 0),
          ('Crayon graphite HB', 'Écriture', 'Bois de cèdre, à tailler. Vendu à l''unité.', 180, 200, true, 0),
          ('Encre sépia 30 ml', 'Écriture', 'Encre à base d''eau pour stylo plume.', 1190, 3, true, 0),
          ('Règle en laiton 15 cm', 'Bureau', 'Graduations gravées, se patine avec le temps.', 1890, 18, true, 0),
          ('Pinces à dessin, lot de 6', 'Bureau', 'Acier noirci, largeur 32 mm.', 540, 60, true, 0),
          ('Buvard grand format', 'Bureau', 'Dix feuilles de 50 par 65 cm.', 980, 0, true, 0)""").update();
    }
  }
}
