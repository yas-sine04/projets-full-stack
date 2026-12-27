import { beforeAll, describe, expect, it, vi } from "vitest";
import { format, legend, ticks, timeTicks } from "./format";

let metrics: typeof import("./metrics"), explore: typeof import("./Explore");
beforeAll(async () => { vi.stubGlobal("addEventListener", () => {}); metrics = await import("./metrics"); explore = await import("./Explore"); });

const text = (v: number, unit: string) => format(v, unit).replace(/\s/g, " ");

describe("lecture des nombres", () => {
  it("choisit une échelle lisible", () => {
    expect(text(0.0421, "percent")).toBe("4,21 %");
    expect(text(0.0312, "s")).toBe("31,2 ms");
    expect(text(5400, "s")).toBe("90 min");
    expect(text(48_200_000, "bytes")).toBe("48,2 Mo");
    expect(text(999_700, "bytes")).toBe("1 Mo");
    expect(text(1234.5, "/s")).toBe("1 235/s");
    expect(text(2_500_000, "")).toBe("2,5 M");
    expect(text(NaN, "")).toBe("indéfini");
  });
  it("gradue avec des nombres ronds", () => {
    expect(ticks(0, 97)).toEqual([0, 25, 50, 75, 100]);
    expect(ticks(0, 0.3)).toEqual([0, 0.1, 0.2, 0.3]);
    expect(ticks(5, 5).length).toBeGreaterThan(2);
    for (let i = 0; i < 500; i++) { const a = (Math.random() - 0.5) * 10 ** (i % 12), b = a + Math.random() * 10 ** (i % 9) + 1e-3, t = ticks(a, b); expect(t[0]).toBeLessThanOrEqual(a + 1e-9 * Math.abs(a)); expect(t.at(-1)).toBeGreaterThanOrEqual(b - 1e-6 * Math.abs(b)); expect(t.length).toBeLessThan(9); }
    expect(timeTicks(0, 3_600_000, 6).length).toBeLessThanOrEqual(7);
  });
  it("nomme les séries", () => {
    expect(legend("{a} sur {b}", { a: "x", b: "y" })).toBe("x sur y");
    expect(legend("", { __name__: "up", job: "web" })).toBe("up (job=web)");
    expect(legend("", {})).toBe("valeur");
  });
});

describe("requêtes", () => {
  it("remplit les variables sans laisser passer de code", () => {
    expect(metrics.fill('x{i=~"$m"}[$interval]', 30, { m: [] })).toBe('x{i=~".*"}[60s]');
    expect(metrics.fill('x{i=~"$m"}', 300, { m: ["a.b", 'c"d'] })).toBe('x{i=~"a\\\\.b|c\\"d"}');
    expect(metrics.fill("label_replace(x, \"$1\")", 15, {})).toContain("$1");
  });
  it("propose de quoi compléter", () => {
    expect(explore.complete("sum(http_re", 11, ["http_requests_total", "up"])).toEqual({ start: 4, options: ["http_requests_total"] });
    expect(explore.complete('up{job="http_re', 15, ["http_requests_total"]).options).toEqual([]);
    expect(explore.suggestion("http_requests_total", {})).toBe("rate(http_requests_total[$interval])");
    expect(explore.suggestion("d_bucket", {})).toContain("histogram_quantile");
    expect(explore.suggestion("temperature", {})).toBe("temperature");
  });
});
