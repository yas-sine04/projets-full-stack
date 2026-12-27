import { describe, expect, it } from "vitest";
import type { Board, BoardEvent, Card, Change } from "./api";
import { abandon, apply, begin, confirm, conflicts, diff, ingest, restart, type Sync, visible } from "./sync";

const card = (id: number, columnId = 1, extra: Partial<Card> = {}): Card => ({
  id, columnId, title: `Carte ${id}`, description: "", assigneeId: null, dueOn: null, version: 1, ...extra,
});
const board = (cards: Card[] = [], seq = 0): Board => ({
  id: 1, name: "Projet", seq, cards, members: [],
  columns: [{ id: 1, name: "À faire" }, { id: 2, name: "En cours" }],
});
const event = (seq: number, change: Change): BoardEvent => ({ ...change, seq, actorId: 1, at: "" });
const move = (cardId: number, columnId: number, index: number): Change => ({ type: "card.moved", data: { cardId, columnId, index } });
const order = (b: Board, columnId = 1) => b.cards.filter((c) => c.columnId === columnId).map((c) => c.id);
const start = (b: Board): Sync => restart(undefined, b);

/** Générateur pseudo-aléatoire reproductible. */
function random(seed: number) {
  return (n: number) => {
    seed = (seed * 1103515245 + 12345) % 2147483648;
    return Math.floor((seed / 2147483648) * n);
  };
}

describe("apply", () => {
  const b = board([card(1), card(2), card(9, 2), card(3)]);
  it.each([
    [move(1, 1, 2), [2, 3, 1], [9]],
    [move(3, 1, 0), [3, 1, 2], [9]],
    [move(2, 1, 1), [1, 2, 3], [9]],
    [move(1, 2, 0), [2, 3], [1, 9]],
    [move(1, 2, 1), [2, 3], [9, 1]],
  ])("déplace une carte %#", (change, first, second) => {
    const next = apply(b, change);
    expect([order(next, 1), order(next, 2)]).toEqual([first, second]);
  });
  it("déplace une colonne", () => {
    expect(apply(b, { type: "column.moved", data: { columnId: 2, index: 0 } }).columns.map((c) => c.id)).toEqual([2, 1]);
  });
  it("retire un membre et le désassigne", () => {
    const member = { userId: 7, name: "A", email: "a", role: "editor" as const };
    const next = apply({ ...board([card(1, 1, { assigneeId: 7 })]), members: [member] }, { type: "member.removed", data: { userId: 7 } });
    expect([next.members, next.cards[0]!.assigneeId]).toEqual([[], null]);
  });
  it("ignore ce qui n'existe plus ou n'est pas connu", () => {
    expect(apply(b, move(404, 1, 0))).toBe(b);
    expect(apply(b, { type: "futur", data: {} } as unknown as Change)).toBe(b);
  });
});

describe("ingest", () => {
  it("aboutit au même état quels que soient l'ordre d'arrivée et les doublons", () => {
    const initial = board([1, 2, 3, 4, 5].map((id) => card(id)));
    for (let seed = 1; seed <= 50; seed++) {
      const next = random(seed);
      const events = Array.from({ length: 30 }, (_, i) => event(i + 1, move(1 + next(5), 1 + next(2), 0)));
      const expected = events.reduce((b, e) => ({ ...apply(b, e), seq: e.seq }), initial);
      const shuffled = [...events, ...events.slice(0, 10)].map((e) => [next(1000), e] as const).sort((a, b) => a[0] - b[0]);
      const result = shuffled.reduce((s, [, e]) => ingest(s, e), start(initial));
      expect(result.board).toEqual(expected);
      expect(result.early).toEqual([]);
    }
  });
  it("attend l'événement manquant", () => {
    const s = ingest(start(board([card(1), card(2)])), event(2, move(2, 1, 0)));
    expect([s.board.seq, order(s.board), s.early.length]).toEqual([0, [1, 2], 1]);
  });
});

describe("restart", () => {
  it("reprend les événements en avance et ignore un instantané périmé", () => {
    const s = ingest(start(board([card(1), card(2)])), event(5, move(2, 1, 0)));
    const fresh = restart(s, board([card(1), card(2)], 4));
    expect([fresh.board.seq, order(fresh.board)]).toEqual([5, [2, 1]]);
    expect(restart(fresh, board([], 3))).toBe(fresh);
  });
});

describe("actions locales", () => {
  const initial = board([card(1), card(2), card(3)]);
  it("s'affichent aussitôt et s'effacent si elles sont refusées", () => {
    const s = begin(start(initial), 1, move(3, 1, 0));
    expect([order(visible(s)), order(s.board)]).toEqual([[3, 1, 2], [1, 2, 3]]);
    expect(order(visible(abandon(s, 1)))).toEqual([1, 2, 3]);
  });
  it("convergent vers l'ordre du serveur malgré une action concurrente", () => {
    // Notre déplacement est en vol quand arrive celui d'un autre, numéroté avant le nôtre.
    let s = begin(start(initial), 1, move(3, 1, 0));
    s = ingest(s, event(1, { type: "card.created", data: { card: card(4) } }));
    s = ingest(s, event(2, move(4, 1, 1)));
    s = confirm(s, 1, event(3, move(3, 1, 0)));
    expect(order(visible(s))).toEqual([3, 1, 4, 2]);
    expect(s.pending).toEqual([]);
  });
  it("restent affichées tant qu'un événement antérieur manque", () => {
    let s = confirm(begin(start(initial), 1, move(3, 1, 0)), 1, event(2, move(3, 1, 0)));
    expect([s.board.seq, order(visible(s)), s.pending.length]).toEqual([0, [3, 1, 2], 1]);
    s = ingest(s, event(1, { type: "board.renamed", data: { name: "N" } }));
    expect([s.board.seq, order(visible(s)), s.pending.length]).toEqual([2, [3, 1, 2], 0]);
  });
  it("ne sont pas rejouées si le direct a devancé la réponse HTTP", () => {
    let s = begin(start(initial), 1, move(3, 1, 0));
    s = ingest(ingest(s, event(1, move(3, 1, 0))), event(2, move(3, 1, 2)));
    s = confirm(s, 1, event(1, move(3, 1, 0)));
    expect([order(visible(s)), s.pending]).toEqual([[1, 2, 3], []]);
  });
});

describe("éditions concurrentes", () => {
  const base = card(1);
  it("n'envoie que les champs modifiés", () => {
    expect(diff(base, { ...base, title: "Neuf", dueOn: "2027-01-01" })).toEqual({ title: "Neuf", dueOn: "2027-01-01" });
  });
  it("ne signale que les champs modifiés des deux côtés différemment", () => {
    expect(conflicts(base, { title: "Moi" }, { ...base, description: "Autre" })).toEqual([]);
    expect(conflicts(base, { title: "Moi" }, { ...base, title: "Autre" })).toEqual(["title"]);
    expect(conflicts(base, { title: "Pareil" }, { ...base, title: "Pareil" })).toEqual([]);
  });
});
