package fr.sesame.webauthn;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import fr.sesame.webauthn.WebAuthn.Credential;
import fr.sesame.webauthn.WebAuthn.Rejected;
import java.net.URI;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class WebAuthnTest {
  private static final String SITE = "http://localhost:8090";
  private final WebAuthn server = new WebAuthn(URI.create(SITE));

  private Credential register(Device d) throws Rejected {
    var r = d.create("defi-1");
    return server.register(r.clientData(), r.data(), "defi-1");
  }

  @ParameterizedTest
  @ValueSource(ints = {-7, -8, -257})
  void acceptsEveryAnnouncedAlgorithm(int algorithm) throws Rejected {
    for (int i = 0; i < (algorithm == -257 ? 2 : 30); i++) {
      Device d = new Device(algorithm, SITE);
      Credential c = register(d);
      assertThat(c.id()).isEqualTo(d.id);
      var r = d.get("defi-2");
      assertThat(server.authenticate(r.clientData(), r.data(), r.signature(), "defi-2", c).signCount()).isEqualTo(1);
    }
  }

  @Test
  void refusesWhateverComesFromElsewhere() throws Rejected {
    List<Consumer<Device>> tricks = List.of(d -> d.origin = "http://localhost:9999", d -> d.origin = "https://localhost.pirate.fr", d -> d.domain = "pirate.fr", d -> d.crossOrigin = "true", d -> d.flags = 1, d -> d.flags = 4, d -> d.flags = 1 | 4 | 16);
    for (var trick : tricks) {
      Device d = new Device(-7, SITE);
      Credential known = register(d);
      trick.accept(d);
      assertThatThrownBy(() -> register(d)).isInstanceOf(Rejected.class);
      var r = d.get("defi-2");
      assertThatThrownBy(() -> server.authenticate(r.clientData(), r.data(), r.signature(), "defi-2", known)).isInstanceOf(Rejected.class);
    }
  }

  @Test
  void refusesReplaysCopiesAndForgeries() throws Rejected {
    Device d = new Device(-7, SITE);
    Credential known = register(d);
    var r = d.get("defi-2");
    assertThatThrownBy(() -> server.authenticate(r.clientData(), r.data(), r.signature(), "defi-3", known)).hasMessage("Défi inattendu");
    Credential after = server.authenticate(r.clientData(), r.data(), r.signature(), "defi-2", known);
    assertThatThrownBy(() -> server.authenticate(r.clientData(), r.data(), r.signature(), "defi-2", after)).hasMessage("Compteur en recul");
    Credential other = register(new Device(-7, SITE));
    assertThatThrownBy(() -> server.authenticate(r.clientData(), r.data(), r.signature(), "defi-2", other)).hasMessage("Signature fausse");
    // Un enregistrement ne peut pas passer pour une connexion.
    var created = d.create("defi-2");
    assertThatThrownBy(() -> server.authenticate(created.clientData(), r.data(), r.signature(), "defi-2", known)).hasMessage("Type inattendu");
    // Chaque octet des données signées compte.
    for (int i = 0; i < r.data().length; i++) {
      byte[] changed = r.data().clone();
      changed[i] ^= 1;
      assertThatThrownBy(() -> server.authenticate(r.clientData(), changed, r.signature(), "defi-2", known)).isInstanceOf(Rejected.class);
    }
  }

  @Test
  void refusesAPointOutsideTheCurve() {
    var r = new Device(-7, SITE).create("defi-1");
    r.data()[r.data().length - 1] ^= 1; // dernier octet de y
    assertThatThrownBy(() -> server.register(r.clientData(), r.data(), "defi-1")).hasMessageContaining("hors de la courbe");
  }

  @Test
  void survivesAnyGarbage() throws Rejected {
    Random random = new Random(7);
    Device d = new Device(-7, SITE);
    var good = d.create("defi-1");
    for (int i = 0; i < 20_000; i++) {
      byte[] b = good.data().clone();
      for (int n = random.nextInt(4); n >= 0; n--) b[random.nextInt(b.length)] = (byte) random.nextInt(256);
      byte[] cut = java.util.Arrays.copyOf(b, random.nextInt(b.length + 1));
      try { server.register(good.clientData(), cut, "defi-1"); } catch (Rejected expected) { /* seul refus permis */ }
      byte[] noise = new byte[random.nextInt(60)];
      random.nextBytes(noise);
      try { Cbor.read(ByteBuffer.wrap(noise)); } catch (IllegalArgumentException expected) { /* idem */ }
    }
    assertThat(Cbor.read(ByteBuffer.wrap(Device.cbor(Map.of("a", List.of(1, -300, new byte[300])))))).isInstanceOf(Map.class);
  }
}
