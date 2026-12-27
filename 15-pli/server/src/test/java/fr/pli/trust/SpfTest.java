package fr.pli.trust;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;

/** La suite de tests officielle de la RFC 7208 (openspf.org), convertie en JSON. */
class SpfTest {
  @Test
  void officialSuite() throws Exception {
    var wrong = new ArrayList<String>();
    int count = 0;
    for (var scenario : new ObjectMapper().readTree(getClass().getResource("/spf.json"))) {
      var zone = new Zone();
      for (var r : scenario.get("zone")) zone.add(r.get(0).asText(), r.get(1).asText(), r.get(2).asText());
      for (var t : scenario.get("tests")) {
        count++;
        var got = Spf.check(zone, Zone.ip(t.get("ip").asText()), t.get("from").asText(), t.get("helo").asText()).name().toLowerCase();
        boolean ok = false;
        for (var e : t.get("expected")) ok |= e.asText().equals(got);
        if (!ok) wrong.add(t.get("name").asText() + " : attendu " + t.get("expected") + ", obtenu " + got);
      }
    }
    assertThat(wrong).isEmpty();
    assertThat(count).isGreaterThan(150);
  }
}
