import { describe, expect, it } from "vitest";
import { duration, ms, percent, segments, ticks } from "./format";

const plain = (s: string) => s.replace(/\s/g, " ");

describe("format", () => {
  it("n'arrondit jamais une panne à 100 %", () => {
    expect(["1", "0.99999", "0.29", "0"].map((r) => plain(percent(Number(r))))).toEqual(["100 %", "99,99 %", "29 %", "0 %"]);
    expect(percent(null)).toBe("–");
  });
  it("choisit l'unité de latence", () => expect([ms(84.6), ms(1540)].map(plain)).toEqual(["85 ms", "1,5 s"]));
  it("exprime les durées", () => {
    expect([30_000, 300_000, 3_600_000, 5_400_000, 200 * 3_600_000].map(duration)).toEqual(["moins d'une minute", "5 min", "1 h", "1 h 30 min", "8 jours"]);
  });
  it("gradue en valeurs rondes couvrant le maximum", () => {
    expect(ticks(183)).toEqual([0, 50, 100, 150, 200]);
    expect(ticks(0)).toEqual([0, 1]);
    for (const max of [3, 97, 1001, 29_999]) expect(ticks(max).at(-1)).toBeGreaterThanOrEqual(max);
  });
  it("coupe la courbe sur les trous et les pannes", () => {
    const b = (at: number, avgMs: number | null) => ({ at, avgMs });
    expect(segments([b(0, 1), b(10, 2), b(20, null), b(30, 3), b(50, 4)], 10).map((s) => s.map((x) => x.at))).toEqual([[0, 10], [30], [50]]);
    expect(segments([], 10)).toEqual([]);
  });
});
