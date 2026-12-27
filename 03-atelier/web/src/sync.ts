/**
 * Synchronisation d'un tableau, sans dépendance à React ni au réseau.
 *
 * `board` n'évolue que par les événements du serveur, appliqués strictement dans l'ordre. Les
 * actions locales pas encore confirmées (`pending`) sont rejouées par-dessus au moment de
 * l'affichage : une action refusée disparaît simplement, sans jamais corrompre l'état.
 */
import type { Board, BoardEvent, Card, CardPatch, Change } from "./api";

export interface Pending {
  key: number;
  change: Change;
  /** Numéro attribué par le serveur, connu une fois l'action acceptée. */
  seq?: number;
}
export interface Sync {
  board: Board;
  /** Événements reçus en avance, dans l'attente de celui qui les précède. */
  early: BoardEvent[];
  pending: Pending[];
}

function insertAt<T>(items: T[], index: number, item: T): T[] {
  return [...items.slice(0, index), item, ...items.slice(index)];
}

export function apply(board: Board, { type, data }: Change): Board {
  switch (type) {
    case "board.renamed":
      return { ...board, name: data.name };
    case "column.created":
      return { ...board, columns: [...board.columns, data.column] };
    case "column.renamed":
      return { ...board, columns: board.columns.map((c) => (c.id === data.column.id ? data.column : c)) };
    case "column.moved": {
      const column = board.columns.find((c) => c.id === data.columnId);
      if (!column) return board;
      return { ...board, columns: insertAt(board.columns.filter((c) => c !== column), data.index, column) };
    }
    case "column.deleted":
      return { ...board, columns: board.columns.filter((c) => c.id !== data.columnId) };
    case "card.created":
      return { ...board, cards: [...board.cards, data.card] };
    case "card.updated":
      return { ...board, cards: board.cards.map((c) => (c.id === data.card.id ? data.card : c)) };
    case "card.moved": {
      const card = board.cards.find((c) => c.id === data.cardId);
      if (!card) return board;
      // `cards` est une seule liste ; seul l'ordre relatif au sein d'une colonne compte.
      const others = board.cards.filter((c) => c !== card);
      const next = others.filter((c) => c.columnId === data.columnId)[data.index];
      return { ...board, cards: insertAt(others, next ? others.indexOf(next) : others.length, { ...card, columnId: data.columnId }) };
    }
    case "card.deleted":
      return { ...board, cards: board.cards.filter((c) => c.id !== data.cardId) };
    case "member.added":
      return { ...board, members: [...board.members, data.member] };
    case "member.updated":
      return { ...board, members: board.members.map((m) => (m.userId === data.member.userId ? data.member : m)) };
    case "member.removed":
      return {
        ...board,
        members: board.members.filter((m) => m.userId !== data.userId),
        cards: board.cards.map((c) => (c.assigneeId === data.userId ? { ...c, assigneeId: null } : c)),
      };
    default:
      // Type inconnu, émis par un serveur plus récent : sans effet ici.
      return board;
  }
}

/** Prend en compte un événement, quel que soit son ordre d'arrivée ; les doublons sont ignorés. */
export function ingest(sync: Sync, event: BoardEvent): Sync {
  if (event.seq <= sync.board.seq || sync.early.some((e) => e.seq === event.seq)) return sync;
  return settle({ ...sync, early: [...sync.early, event].sort((a, b) => a.seq - b.seq) });
}

/** Repart d'un instantané complet, sauf s'il est plus ancien que l'état connu. */
export function restart(sync: Sync | undefined, snapshot: Board): Sync {
  if (!sync) return { board: snapshot, early: [], pending: [] };
  return snapshot.seq < sync.board.seq ? sync : settle({ ...sync, board: snapshot });
}

function settle({ board, early, pending }: Sync): Sync {
  let rest = early.filter((e) => e.seq > board.seq);
  while (rest[0]?.seq === board.seq + 1) {
    board = { ...apply(board, rest[0]), seq: rest[0].seq };
    rest = rest.slice(1);
  }
  return { board, early: rest, pending: pending.filter((p) => p.seq === undefined || p.seq > board.seq) };
}

export function begin(sync: Sync, key: number, change: Change): Sync {
  return { ...sync, pending: [...sync.pending, { key, change }] };
}
/** L'action reste affichée jusqu'à ce que l'état confirmé la contienne, ce qui évite tout clignotement. */
export function confirm(sync: Sync, key: number, event: BoardEvent): Sync {
  return ingest(settle({ ...sync, pending: sync.pending.map((p) => (p.key === key ? { ...p, seq: event.seq } : p)) }), event);
}
export function abandon(sync: Sync, key: number): Sync {
  return { ...sync, pending: sync.pending.filter((p) => p.key !== key) };
}

export const visible = (sync: Sync): Board => sync.pending.reduce((board, p) => apply(board, p.change), sync.board);

const FIELDS = ["title", "description", "assigneeId", "dueOn"] as const;

/** Champs que `edited` a changés par rapport à `base`. */
export function diff(base: Card, edited: Card): CardPatch {
  return Object.fromEntries(FIELDS.filter((f) => edited[f] !== base[f]).map((f) => [f, edited[f]]));
}

/** Champs modifiés à la fois par nous et par quelqu'un d'autre, vers des valeurs différentes. */
export function conflicts(base: Card, mine: CardPatch, theirs: Card): (keyof CardPatch)[] {
  return FIELDS.filter((f) => f in mine && theirs[f] !== base[f] && theirs[f] !== mine[f]);
}
