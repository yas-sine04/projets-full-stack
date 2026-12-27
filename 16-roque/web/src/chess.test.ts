import { expect, test } from "vitest";
import { balance, chances, clock, follow, name, pieceName, score, square, squares, START, tempo, typed, verdict, written } from "./chess";

test("lit une position", () => {
  const s = squares(START);
  expect([s[square("e1")], s[square("d8")], s[square("a2")], s[square("e4")]]).toEqual(["K", "q", "P", null]);
  expect(name(square("h8"))).toBe("h8");
});
test("une pièce qui bouge garde son identité", () => {
  const a = follow([], START), b = follow(a, "rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq - 0 1");
  expect(b.find((p) => p.at === square("e4"))!.key).toBe(a.find((p) => p.at === square("e2"))!.key);
  expect(b).toHaveLength(32);
  // Le roque déplace deux pièces, chacune la sienne.
  const c = follow([], "4k3/8/8/8/8/8/8/R3K2R w KQ - 0 1"), d = follow(c, "4k3/8/8/8/8/8/8/R4RK1 b - - 1 1");
  expect(d.find((p) => p.at === square("f1"))!.key).toBe(c.find((p) => p.at === square("h1"))!.key);
});
test("une prise retire la bonne pièce", () => {
  const a = follow([], "4k3/8/8/3p4/4P3/8/8/4K3 w - - 0 1"), b = follow(a, "4k3/8/8/3P4/8/8/8/4K3 b - - 0 1");
  expect(b).toHaveLength(3);
  expect(b.find((p) => p.piece === "P")!.key).toBe(a.find((p) => p.piece === "P")!.key);
});
test("compte le matériel", () => {
  expect(balance(START, "white")).toEqual({ points: 0, extra: [] });
  expect(balance("4k3/8/8/8/8/8/8/RN2K3 w - - 0 1", "white")).toEqual({ points: 8, extra: ["r", "n"] });
  expect(balance("4k3/8/8/8/8/8/8/RN2K3 w - - 0 1", "black")).toEqual({ points: -8, extra: [] });
});
test("écrit à la française", () => {
  expect(["Nf3", "Qxe7+", "e8=Q#", "O-O", "Rad1"].map((s) => written(s, "fr"))).toEqual(["Cf3", "Dxe7+", "e8=D#", "O-O", "Tad1"]);
  expect(written("Nf3", "en")).toBe("Nf3");
  expect([pieceName("Q"), pieceName("p")]).toEqual(["dame blanche", "pion noir"]);
});
test("comprend les coups tapés", () => {
  const legal = ["g1f3", "g1h3", "e2e4", "e2e3"];
  expect([typed("Cf3", START, legal, "fr"), typed("Nf3", START, legal, "en"), typed("e4", START, legal, "fr"), typed("e2-e4", START, legal, "fr")]).toEqual(["g1f3", "g1f3", "e2e4", "e2e4"]);
  expect([typed("Nf3", START, legal, "fr"), typed("Cf6", START, legal, "fr"), typed("", START, legal, "fr"), typed("bla", START, legal, "fr")]).toEqual([null, null, null, null]);
  const two = "4k3/8/8/8/8/8/8/R4RK1 w - - 0 1";
  expect([typed("Td1", two, ["a1d1", "f1d1"], "fr"), typed("Tad1", two, ["a1d1", "f1d1"], "fr")]).toEqual([null, "a1d1"]);
  const up = "4k3/P7/8/8/8/8/8/4K2R w K - 0 1", all = ["a7a8q", "a7a8r", "a7a8b", "a7a8n", "e1g1"];
  expect([typed("a8=C", up, all, "fr"), typed("a8", up, all, "fr"), typed("O-O", up, all, "fr"), typed("O-O-O", up, all, "fr")]).toEqual(["a7a8n", "a7a8q", "e1g1", null]);
});
test("affiche le temps", () => {
  expect([180_000, 179_001, 60_000, 20_000, 19_990, 900, 0, -50, 5_400_000].map(clock)).toEqual(["3:00", "3:00", "1:00", "0:20", "0:19.9", "0:00.9", "0:00.0", "0:00.0", "1:30:00"]);
  expect([tempo(3, 2), tempo(0.5, 0), tempo(1.5, 1), tempo(null, null)]).toEqual(["3+2", "½+0", "1,5+1", "Sans pendule"]);
});
test("dit qui est mieux", () => {
  expect(chances({ cp: 0, best: null, line: [] })).toBe(50);
  expect(chances({ winner: "black", mate: -3, best: null, line: [] })).toBe(0);
  expect([score({ cp: -135, best: null, line: [] }), score({ cp: 20, best: null, line: [] }), score({ winner: "white", mate: 2, best: null, line: [] }), score({ winner: "white", mate: 0, best: null, line: [] })]).toEqual(["−1,4", "+0,2", "Mat en 2", "Mat"]);
  expect(verdict({ status: "draw", reason: "time" })).toBe("Partie nulle, au temps, faute de matériel");
});
