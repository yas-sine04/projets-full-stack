import { describe, expect, it } from "vitest";
import { guidedLines, journalFor, RATES } from "./guide";
import { euros, parseAmount, toInput } from "./money";

const sum = (values: number[]) => values.reduce((a, b) => a + b, 0);

describe("saisie guidée", () => {
  it("est toujours équilibrée, au centime près", () => {
    for (let total = 1; total < 3000; total += 7) {
      for (const rate of RATES) {
        for (const kind of ["expense", "income"] as const) {
          const lines = guidedLines(kind, "606", "512", total, rate);
          expect(sum(lines.map((l) => l.debit))).toBe(total);
          expect(sum(lines.map((l) => l.credit))).toBe(total);
        }
      }
    }
  });
  it("calcule la TVA et choisit son compte", () => {
    expect(guidedLines("expense", "6064", "512", 12_000, 200)).toEqual([{ account: "6064", label: "", debit: 10_000, credit: 0 }, { account: "44566", label: "", debit: 2_000, credit: 0 }, { account: "512", label: "", debit: 0, credit: 12_000 }]);
    expect(guidedLines("expense", "2183", "404", 12_000, 200)[1]!.account).toBe("44562");
    expect(guidedLines("income", "706", "411", 10_550, 55).map((l) => l.credit)).toEqual([0, 10_000, 550]);
    expect(guidedLines("income", "706", "512", 100, 0)).toHaveLength(2);
    expect([journalFor("expense", "401"), journalFor("income", "411"), journalFor("income", "512")]).toEqual(["AC", "VE", "BQ"]);
  });
});

describe("montants", () => {
  it("lit ce que les gens écrivent", () => {
    expect(["1 234,5", "1\u202f234.50 €", "0,07", "12", ",5", "12,"].map(parseAmount)).toEqual([123_450, 123_450, 7, 1_200, 50, 1_200]);
    for (const bad of ["", "abc", "-5", "1,234", "1,2,3", "1e3"]) expect(parseAmount(bad)).toBeNull();
  });
  it("aller et retour", () => {
    for (const cents of [1, 10, 99, 100, 123_456_789]) expect(parseAmount(toInput(cents))).toBe(cents);
    expect(euros(-5)).toBe("−0,05");
    expect(euros(-0)).toBe("0,00");
  });
});
