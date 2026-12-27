import { describe, expect, it } from "vitest";
import { Book, type Incoming, type OperationMessage } from "./book";
import { parseTable, writeTable } from "./clipboard";
import { boxName, boxOf, cellName, columnName, expectsRef, movePoint, type Structure } from "./refs";

const insertRow = (index: number, count = 1): Structure => ({ axis: "ROW", insert: true, index, count });

function setup() {
  const sent: OperationMessage[] = [];
  const problems: string[] = [];
  const moves: [Structure, boolean][] = [];
  const book = new Book((m) => sent.push(m), (p) => problems.push(p), (s, mine) => moves.push([s, mine]));
  const state = (version: number, cells: [number, number, string, string, "TEXT"][] = []): Incoming => ({ type: "state", version, title: "T", role: "EDITOR", you: "k", cells, people: [] });
  const accept = (version: number, extra: object = {}) => book.receive({ type: "accepted", id: sent.at(-1)!.id, version, structure: null, cells: [], undo: { structure: null, edits: [{ row: 0, col: 0, input: `avant${version}` }] }, ...extra } as Incoming);
  book.receive(state(0));
  return { book, sent, problems, moves, state, accept };
}
const write = (book: Book, row: number, input: string) => book.apply({ structure: null, edits: [{ row, col: 0, input }] });

describe("références", () => {
  it("nomme cellules et plages", () => {
    expect([0, 25, 26, 51].map(columnName)).toEqual(["A", "Z", "AA", "AZ"]);
    expect(cellName({ row: 9, col: 27 })).toBe("AB10");
    expect(boxName(boxOf({ row: 4, col: 2 }, { row: 0, col: 0 }))).toBe("A1:C5");
  });
  it("suit insertions et suppressions", () => {
    expect(movePoint({ row: 5, col: 1 }, insertRow(5, 2))).toEqual({ row: 7, col: 1 });
    expect(movePoint({ row: 5, col: 1 }, { ...insertRow(4, 2), insert: false })).toBeUndefined();
    expect(movePoint({ row: 1999, col: 1 }, insertRow(0))).toBeUndefined();
    expect(movePoint({ row: 5, col: 3 }, { axis: "COL", insert: false, index: 0, count: 2 })).toEqual({ row: 5, col: 1 });
  });
  it("sait où une référence peut être insérée", () => {
    for (const formula of ["=", "=A1+", "=SOMME(", "=SI(A1>5; ", "=B2:"]) expect(expectsRef(formula, formula.length), formula).toBe(true);
    for (const formula of ["", "3+", "=A1", "=SOMME(A1)"]) expect(expectsRef(formula, formula.length), formula).toBe(false);
  });
});

describe("presse-papiers", () => {
  it("lit et écrit les tableaux", () => {
    expect(parseTable("a\tb\r\n1\t\r\n")).toEqual([["a", "b"], ["1", ""]]);
    expect(parseTable('"deux\nlignes"\t"dit ""oui"""')).toEqual([["deux\nlignes", 'dit "oui"']]);
    expect(parseTable('5" de large\t"ouvert')).toEqual([['5" de large', '"ouvert']]);
    const table = [["a\tb", '"x"', ""], ["é", "=A1", "c\nd"]];
    expect(parseTable(writeTable(table))).toEqual(table);
  });
});

describe("synchronisation", () => {
  it("affiche la saisie en attente, puis la valeur confirmée", () => {
    const { book, accept } = setup();
    write(book, 0, "=1+1");
    expect(book.cell(0, 0)).toMatchObject({ text: "…", pending: true });
    accept(1, { cells: [[0, 0, "=1+1", "2", "NUMBER"]] });
    expect(book.cell(0, 0)).toEqual({ input: "=1+1", text: "2", kind: "NUMBER" });
    expect(book.unsaved).toBe(0);
  });
  it("déplace une saisie en attente quand quelqu'un insère au-dessus", () => {
    const { book, moves } = setup();
    write(book, 3, "x");
    book.receive({ type: "change", version: 1, structure: insertRow(0), cells: [], by: "autre" });
    expect(book.cell(3, 0)).toBeUndefined();
    expect(book.cell(4, 0)?.text).toBe("x");
    expect(moves).toEqual([[insertRow(0), false]]);
  });
  it("renvoie à l'identique après une coupure", () => {
    const { book, sent, state } = setup();
    write(book, 3, "x");
    book.receive(state(4));
    expect(sent).toHaveLength(2);
    expect(sent[1]).toBe(sent[0]);
    expect(sent[1]!.base).toBe(0);
  });
  it("retire la saisie refusée et l'explique", () => {
    const { book, sent, problems } = setup();
    write(book, 0, "x");
    book.receive({ type: "refused", id: sent[0]!.id, code: "TOO_HEAVY", message: "Trop lourd" });
    expect(book.cell(0, 0)).toBeUndefined();
    expect(problems).toEqual(["Trop lourd"]);
  });
  it("n'envoie pas ce que le serveur couperait", () => {
    const { book, sent, problems } = setup();
    book.apply({ structure: null, edits: Array.from({ length: 3000 }, (_, row) => ({ row: row % 2000, col: 0, input: "x".repeat(2000) })) });
    expect(sent).toHaveLength(0);
    expect(book.unsaved).toBe(0);
    expect(problems[0]).toContain("trop volumineux");
  });
  it("annule et rétablit, même demandé avant la confirmation", () => {
    const { book, sent, accept } = setup();
    write(book, 0, "a");
    book.undo();
    expect(sent).toHaveLength(1);
    accept(1);
    expect(sent[1]).toMatchObject({ base: 1, edits: [{ input: "avant1" }] });
    accept(2);
    expect([book.canUndo, book.canRedo]).toEqual([false, true]);
    book.redo();
    expect(sent[2]).toMatchObject({ edits: [{ input: "avant2" }] });
    accept(3);
    expect([book.canUndo, book.canRedo]).toEqual([true, false]);
    write(book, 1, "b");
    accept(4);
    expect(book.canRedo).toBe(false);
  });
  it("oublie l'historique quand un autre déplace les lignes", () => {
    const { book, accept } = setup();
    write(book, 0, "a");
    accept(1);
    book.receive({ type: "change", version: 2, structure: null, cells: [], by: "autre" });
    expect(book.canUndo).toBe(true);
    book.receive({ type: "change", version: 3, structure: insertRow(0), cells: [], by: "autre" });
    expect(book.canUndo).toBe(false);
  });
});
