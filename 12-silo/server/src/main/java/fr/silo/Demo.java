package fr.silo;

import fr.silo.core.Change.AccessKey;
import fr.silo.core.Change.Rule;
import fr.silo.core.Change.Versioning;
import fr.silo.core.Checksums;
import fr.silo.core.Store;
import fr.silo.core.Store.About;
import fr.silo.core.Store.Condition;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Random;

/** Quelques compartiments pour découvrir la console. Ne touche à rien s'il y en a déjà. */
final class Demo {
  private Demo() {}

  static void fill(Store store) throws IOException {
    if (!store.catalog.buckets.isEmpty()) return;
    store.createBucket("photos");
    store.createBucket("sauvegardes");
    store.createBucket("site-web");
    store.configure("site-web", Versioning.ENABLED, List.of(new Rule("anciennes-versions", "", true, 0, 30, 7, false)));
    store.configure("sauvegardes", null, List.of(new Rule("un-an", "base/", true, 365, 0, 7, false)));
    String[][] places = {{"bretagne", "#0b7285", "#e8d8a8"}, {"alpes", "#5c7cfa", "#f1f3f5"}, {"provence", "#7048e8", "#ffd43b"}};
    for (String[] p : places) for (int n = 1; n <= 4; n++) {
      put(store, "photos", "vacances/" + p[0] + "/" + p[0] + "-" + n + ".svg", "image/svg+xml", landscape(p[1], p[2], n).getBytes(StandardCharsets.UTF_8));
    }
    Random random = new Random(12);
    for (int month = 9; month <= 12; month++) { byte[] archive = new byte[400_000 + random.nextInt(2_500_000)]; random.nextBytes(archive); put(store, "sauvegardes", "base/2026-%02d-01.dump".formatted(month), "application/octet-stream", archive); }
    put(store, "sauvegardes", "LISEZMOI.txt", "text/plain; charset=utf-8", "Une copie de la base par mois.\n".getBytes(StandardCharsets.UTF_8));
    for (String title : List.of("Bientôt ouvert", "Bienvenue", "Bienvenue à l'atelier")) put(store, "site-web", "index.html", "text/html; charset=utf-8", ("<!doctype html><title>" + title + "</title><h1>" + title + "</h1>\n").getBytes(StandardCharsets.UTF_8));
    put(store, "site-web", "style.css", "text/css", "body { font: 1.1rem/1.6 sans-serif; margin: 3rem; }\n".getBytes(StandardCharsets.UTF_8));
    store.saveKey(new AccessKey("DEMO-SITE", "demo-site-secret-2026", "Mise en ligne du site", false, Map.of("site-web", "write", "photos", "read"), System.currentTimeMillis()));
  }

  private static void put(Store store, String bucket, String key, String type, byte[] content) throws IOException {
    var blob = store.blobs.write(new ByteArrayInputStream(content), (b, n) -> {});
    store.put(bucket, key, blob, new About(HexFormat.of().formatHex(Checksums.sha("MD5").digest(content)), Map.of("content-type", type), Map.of(), null), Condition.NONE);
  }

  private static String landscape(String sky, String ground, int n) {
    Random r = new Random(n * 31L + sky.hashCode());
    StringBuilder hills = new StringBuilder();
    for (int layer = 0; layer < 3; layer++) {
      int base = 210 + layer * 50;
      hills.append("<path opacity=\"").append(0.45 + layer * 0.25).append("\" fill=\"").append(ground).append("\" d=\"M0 400V").append(base);
      for (int x = 0; x < 600; x += 150) hills.append("q75 ").append(-30 - r.nextInt(80)).append(" 150 0");
      hills.append("V400Z\"/>");
    }
    return "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 600 400\"><rect width=\"600\" height=\"400\" fill=\"" + sky + "\"/><circle cx=\"" + (80 + r.nextInt(440)) + "\" cy=\"" + (60 + r.nextInt(70)) + "\" r=\"32\" fill=\"#fff\"/>" + hills + "</svg>\n";
  }
}
