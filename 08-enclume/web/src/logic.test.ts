import { describe, expect, it } from "vitest";
import { highlightLines, languageOf, splitLines } from "./highlight";
import { cleanLog, duration, stages } from "./pipeline";
import { spotKey, spotOf } from "./spot";
import type { FileDiff, Job } from "./types";

describe("coloration", () => {
  it("garde des balises équilibrées sur chaque ligne", () => {
    expect(splitLines('<span class="a">x\n<span class="b">y</span>\nz</span>w')).toEqual(['<span class="a">x</span>', '<span class="a"><span class="b">y</span></span>', '<span class="a">z</span>w']);
    const lines = highlightLines("/* un\n deux */\nclass A {}", "java");
    expect(lines).toHaveLength(3);
    for (const line of lines) expect(line.match(/<span/g)?.length ?? 0).toBe(line.match(/<\/span/g)?.length ?? 0);
  });
  it("échappe toujours le texte", () => {
    for (const language of [undefined, "typescript", "xml", "markdown", "java"]) expect(highlightLines("<img src=x onerror=alert(1)>", language).join("")).not.toContain("<img");
  });
  it("reconnaît le langage", () => {
    expect([languageOf("src/App.tsx"), languageOf("deploy/Dockerfile"), languageOf("LICENCE")]).toEqual(["typescript", "dockerfile", undefined]);
  });
});

describe("différences", () => {
  it("commente une ligne supprimée dans l'ancienne version", () => {
    const file = { oldPath: "avant.txt", newPath: "apres.txt" } as FileDiff;
    expect(spotOf(file, { before: 4, after: 0, text: "" })).toEqual({ path: "avant.txt", oldSide: true, line: 4 });
    expect(spotOf(file, { before: 4, after: 7, text: "" })).toEqual({ path: "apres.txt", oldSide: false, line: 7 });
    expect(spotKey({ path: "a", oldSide: true, line: 1 })).not.toBe(spotKey({ path: "a", oldSide: false, line: 1 }));
  });
});

describe("pipelines", () => {
  const job = (name: string, ...needs: string[]) => ({ name, needs }) as Job;
  it("range les travaux par étape", () => {
    expect(stages([job("d", "b", "c"), job("a"), job("b", "a"), job("c"), job("e", "d")]).map((s) => s.map((j) => j.name))).toEqual([["a", "c"], ["b"], ["d"], ["e"]]);
  });
  it("nettoie le journal", () => {
    expect(cleanLog("\x1b[32mok\x1b[0m\r\n10 %\r50 %\r100 %\nfin")).toBe("ok\n100 %\nfin");
  });
  it("écrit les durées", () => {
    const at = (s: number) => new Date(s * 1000).toISOString();
    expect([duration(null, null), duration(at(0), at(59)), duration(at(0), at(125)), duration(at(0), null, 3_720_000)]).toEqual(["", "59 s", "2 min 5 s", "1 h 2 min"]);
  });
});
