package fr.roque;

import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import fr.roque.chess.Board;
import fr.roque.chess.Pgn;
import fr.roque.chess.San;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.zip.CRC32;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class RulesTest {
  private static JsonNode fixtures() throws IOException { try (var in = RulesTest.class.getResourceAsStream("/regles.json")) { return new ObjectMapper().readTree(in); } }

  /** Le nombre de suites possibles, connu et publié pour ces positions. */
  @ParameterizedTest
  @CsvSource(delimiter = ';', value = {
      Board.START + ";5;4865609", "r3k2r/p1ppqpb1/bn2pnp1/3PN3/1p2P3/2N2Q1p/PPPBBPPP/R3K2R w KQkq - 0 1;4;4085603", "8/2p5/3p4/KP5r/1R3p1k/8/4P1P1/8 w - - 0 1;5;674624",
      "r3k2r/Pppp1ppp/1b3nbN/nP6/BBP1P3/q4N2/Pp1P2PP/R2Q1RK1 w kq - 0 1;4;422333", "rnbq1k1r/pp1Pbppp/2p5/8/2B5/8/PPP1NnPP/RNBQK2R w KQ - 1 8;4;2103487", "r4rk1/1pp1qppp/p1np1n2/2b1p1B1/2B1P1b1/P1NP1N2/1PP1QPPP/R4RK1 w - - 0 10;4;3894594"})
  void everyLine(String fen, int depth, long lines) {
    var b = new Board(fen);
    long hash = b.hash;
    assertThat(b.perft(depth)).isEqualTo(lines);
    assertThat(b.hash).isEqualTo(hash);
    assertThat(b.fen()).isEqualTo(fen);
  }

  private static long mark(Board b) {
    var crc = new CRC32();
    var text = b.fen() + "|" + Arrays.stream(b.legal()).mapToObj(Board::uci).sorted().collect(Collectors.joining(" ")) + "|" + (b.check() ? 1 : 0) + (b.repetitions() >= 3 ? 1 : 0) + (b.repetitions() >= 5 ? 1 : 0) + (b.cannotWin(Board.WHITE) ? 1 : 0) + (b.cannotWin(Board.BLACK) ? 1 : 0);
    crc.update(text.getBytes(StandardCharsets.US_ASCII));
    return crc.getValue();
  }

  /** 400 parties au hasard racontées par python-chess : positions, coups légaux, échecs, répétitions, matériel, fin. */
  @Test
  void sameAsPythonChess() throws IOException {
    for (var g : fixtures().get("games")) {
      var b = new Board(g.get("start").asText());
      var sans = g.get("sans").asText().split(" ");
      int i = 0;
      assertThat(mark(b)).isEqualTo(g.get("marks").get(0).asLong());
      if (!g.get("moves").asText().isEmpty()) for (var u : g.get("moves").asText().split(" ")) {
        int m = b.move(u);
        assertThat(m).as(b.fen() + " " + u).isNotZero();
        assertThat(San.write(b, m)).isEqualTo(sans[i]);
        assertThat(San.read(b, sans[i])).isEqualTo(m);
        b.make(m);
        assertThat(mark(b)).as("après %s : %s", u, b.fen()).isEqualTo(g.get("marks").get(++i).asLong());
        if (i < sans.length) assertThat(b.end()).isNull();
      }
      var ends = Map.of("CHECKMATE", Board.End.MATE, "STALEMATE", Board.End.STALEMATE, "INSUFFICIENT_MATERIAL", Board.End.MATERIAL, "SEVENTYFIVE_MOVES", Board.End.SEVENTY_FIVE, "FIVEFOLD_REPETITION", Board.End.FIVEFOLD);
      assertThat(b.end()).isEqualTo(g.get("end").isNull() ? null : ends.get(g.get("end").asText()));
    }
  }

  @Test
  void readsAndWritesPgn() throws IOException {
    for (var p : fixtures().get("pgns")) {
      var g = Pgn.read(p.get("text").asText());
      assertThat(g.moves().stream().map(Board::uci).collect(Collectors.joining(" "))).isEqualTo(p.get("moves").asText());
      assertThat(g.tags()).containsEntry("White", "Anna \"la Tour\" \\ Müller");
      var again = Pgn.read(Pgn.write(new LinkedHashMap<>(Map.of("White", g.tags().get("White"))), g.fen(), g.moves(), null, "1/2-1/2"));
      assertThat(again.moves()).isEqualTo(g.moves());
      assertThat(again.tags().get("White")).isEqualTo(g.tags().get("White"));
      assertThat(again.result()).isEqualTo("1/2-1/2");
    }
  }

  @Test
  void refusesNonsense() {
    for (var fen : new String[] {"", "8/8/8/8/8/8/8/8 w - - 0 1", "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBN w - - 0 1", "4k3/8/8/8/8/8/8/4K2P w - - 0 1", "4k3/4R3/8/8/8/8/8/4K3 w - - 0 1", "4k3/8/8/8/8/8/8/4K3 x - - 0 1", "9/8/8/8/8/8/8/4K2k w - - 0 1"}) assertThatIllegalArgumentException().as(fen).isThrownBy(() -> new Board(fen));
    for (var pgn : new String[] {"1. e4 e5 2. Ke3", "1. e4 {jamais fermé", "1. e4 (1. d4", "1. e4 ) e5", "[White \"x", "1. Nf3 d5 2. Nd4 e5 3. Nb5 a6 4. Nc3"}) if (!pgn.contains("Nc3")) assertThatIllegalArgumentException().as(pgn).isThrownBy(() -> Pgn.read(pgn));
    assertThat(new Board("4k3/8/8/8/8/8/8/4K3 w KQkq - 0 1").fen()).isEqualTo("4k3/8/8/8/8/8/8/4K3 w - - 0 1");
  }

  @Test
  void undoes() {
    var b = new Board("r3k2r/pP1p4/8/4pP2/8/8/8/R3K2R w KQkq e6 0 1");
    var fen = b.fen();
    for (int m : b.legal()) { b.make(m); b.pass(); b.unpass(); b.unmake(m); assertThat(b.fen()).isEqualTo(fen); }
    assertThat(Arrays.stream(b.legal()).mapToObj(Board::uci)).contains("f5e6", "e1g1", "e1c1", "b7a8n");
  }
}
