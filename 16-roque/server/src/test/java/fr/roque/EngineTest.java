package fr.roque;

import static org.assertj.core.api.Assertions.*;

import fr.roque.chess.Board;
import fr.roque.chess.San;
import fr.roque.engine.Search;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class EngineTest {
  private static final Search SEARCH = new Search(18);

  @ParameterizedTest
  @CsvSource(delimiter = ';', value = {
      "6k1/5ppp/8/8/8/8/5PPP/3R2K1 w - - 0 1;Rd8#;1", "r1bq2r1/b4pk1/p1pp1p2/1p2pP2/1P2P1PB/3P4/1PPQ2P1/R3K2R w - - 0 1;Qh6+;2", "r5rk/5p1p/5R2/4B3/8/8/7P/7K w - - 0 1;Ra6+;3", "1k1r4/pp1b1R2/3q2pp/4p3/2B5/4Q3/PPP2B2/2K5 b - - 0 1;Qd1+;3"})
  void findsMates(String fen, String move, int moves) {
    var r = SEARCH.best(new Board(fen), 12, 3_000_000, 0, null);
    assertThat(San.write(new Board(fen), r.best())).isEqualTo(move);
    assertThat(r.mate()).isEqualTo(moves);
  }

  @ParameterizedTest
  @CsvSource(delimiter = ';', value = {
      "2rr3k/pp3pp1/1nnqbN1p/3pN3/2pP4/2P3Q1/PPB4P/R4RK1 w - - 0 1;Qg6", "8/7p/5k2/5p2/p1p2P2/Pr1pPK2/1P1R3P/8 b - - 0 1;Rxb2", "5rk1/1ppb3p/p1pb4/6q1/3P1p1r/2P1R2P/PP1BQ1P1/5RKN w - - 0 1;Rg3",
      "r1bq2rk/pp3pbp/2p1p1pQ/7P/3P4/2PB1N2/PP3PPR/2KR4 w - - 0 1;Qxh7+", "5k2/6pp/p1qN4/1p1p4/3P4/2PKP2Q/PP3r2/3R4 b - - 0 1;Qc4+",
      "2k5/8/8/8/8/8/4P3/4K3 w - - 0 1;Kd2 Kf2 Kd1 Kf1"})
  void findsGoodMoves(String fen, String moves) {
    assertThat(moves.split(" ")).contains(San.write(new Board(fen), SEARCH.best(new Board(fen), 30, 3_000_000, 0, null).best()));
  }

  @Test
  void bothSidesAreEqual() {
    // La même position vue par l'autre camp vaut autant.
    var white = SEARCH.best(new Board("r1bqkbnr/pppp1ppp/2n5/4p3/2B1P3/5N2/PPPP1PPP/RNBQK2R b KQkq - 3 3"), 1, 100_000, 0, null);
    SEARCH.forget();
    var black = SEARCH.best(new Board("rnbqk2r/pppp1ppp/5n2/2b1p3/4P3/2N5/PPPP1PPP/R1BQKBNR w KQkq - 3 3"), 1, 100_000, 0, null);
    assertThat(white.score()).isEqualTo(black.score());
  }

  @Test
  void drawsAndEnds() {
    assertThat(SEARCH.best(new Board("7k/5Q2/6K1/8/8/8/8/8 b - - 0 1"), 5, 10_000, 0, null).best()).isZero();
    assertThat(Math.abs(SEARCH.best(new Board("8/8/4k3/8/8/3NB1n1/8/4K3 w - - 98 80"), 8, 500_000, 0, null).score())).isLessThan(60);
    // Perdu, sauf à répéter les échecs.
    assertThat(SEARCH.best(new Board("6k1/5pp1/8/8/8/8/q5PP/4Q2K w - - 0 1"), 6, 500_000, 0, null).score()).isGreaterThan(-400);
  }

  @Test
  void levelsPlayLegalMovesAndStrongerOnesWin() {
    var random = new Random(4);
    double points = 0;
    for (int g = 0; g < 10; g++) {
      var b = new Board();
      int strong = g % 2, plies = 0;
      while (b.end() == null && b.repetitions() < 3 && b.fifty < 100 && plies++ < 200) {
        int m = SEARCH.choose(b, b.turn == strong ? 5 : 2, random);
        assertThat(b.move(Board.uci(m))).isEqualTo(m);
        b.make(m);
      }
      points += b.end() == Board.End.MATE ? b.turn == strong ? 0 : 1 : 0.5;
    }
    assertThat(points).isGreaterThanOrEqualTo(8);
  }
}
