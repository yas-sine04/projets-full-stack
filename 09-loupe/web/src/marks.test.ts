import { describe, expect, it } from "vitest";
import { pieces } from "./marks";

describe("surlignage", () => {
  it("découpe sans rien perdre", () => {
    const text = "le loyer et les charges";
    const cut = pieces(text, [{ start: 3, end: 8, leaf: 0 }, { start: 16, end: 23, leaf: 1 }]);
    expect(cut.filter((p) => p.mark).map((p) => p.text)).toEqual(["loyer", "charges"]);
    expect(cut.map((p) => p.text).join("")).toBe(text);
  });
  it("accepte des marques aux bords et collées", () => {
    expect(pieces("abcd", [{ start: 0, end: 2, leaf: 0 }, { start: 2, end: 4, leaf: 0 }])).toEqual([{ text: "ab", mark: true }, { text: "cd", mark: true }]);
    expect(pieces("", [])).toEqual([]);
  });
});
