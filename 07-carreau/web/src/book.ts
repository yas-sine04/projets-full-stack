import { keyOf, moveKeys, type Structure } from "./refs";

export type Kind = "NUMBER" | "TEXT" | "BOOL" | "ERROR";
export interface Cell { input: string; text: string; kind: Kind }
export type Role = "OWNER" | "EDITOR" | "VIEWER";
export interface Person { key: string; name: string; row: number; col: number }
export interface Edit { row: number; col: number; input: string; expected?: string | null; shiftRows?: number; shiftCols?: number }
export interface Change { structure: Structure | null; edits: Edit[] }
type WireCell = [number, number, string, string, Kind];

export type Incoming =
  | { type: "state"; version: number; title: string; role: Role; you: string; cells: WireCell[]; people: Person[] }
  | { type: "change"; version: number; structure: Structure | null; cells: WireCell[]; by: string }
  | { type: "accepted"; id: string; version: number; structure: Structure | null; cells: WireCell[]; undo: Change | null }
  | { type: "refused"; id: string; code: string; message: string }
  | { type: "people"; people: Person[] }
  | { type: "title"; title: string };

export interface OperationMessage extends Change { id: string; base: number }
/** En deçà de la taille au-delà de laquelle le serveur coupe la connexion (16 Mo). */
const MAX_SIZE = 5_000_000;
type Origin = "edit" | "undo" | "redo";
interface Pending { message: OperationMessage; origin: Origin; overlay: Map<number, string> }

/**
 * Copie locale de la feuille. Une saisie s'affiche aussitôt en attente, par-dessus les cellules confirmées ; le
 * serveur décide de l'ordre et renvoie les valeurs calculées. Ne connaît ni React ni le réseau.
 */
export class Book {
  title = "";
  role: Role = "VIEWER";
  you = "";
  version = 0;
  loaded = false;
  people: Person[] = [];
  private cells = new Map<number, Cell>();
  private pending = new Map<string, Pending>();
  private undos: Change[] = [];
  private redos: Change[] = [];
  /** Annulations demandées avant que la dernière modification soit confirmée. */
  private waiting: ("undo" | "redo")[] = [];

  constructor(
    private readonly send: (message: OperationMessage) => void,
    private readonly notify: (problem: string) => void = () => {},
    /** Appelé quand les lignes ou colonnes bougent, pour déplacer sélection et saisie en cours. */
    private readonly onMove: (structure: Structure, mine: boolean) => void = () => {},
  ) {}

  get canUndo() { return this.undos.length > 0 || this.pending.size > 0; }
  get canRedo() { return this.redos.length > 0; }
  get unsaved() { return this.pending.size; }
  get editable() { return this.loaded && this.role !== "VIEWER"; }

  cell(row: number, col: number): (Cell & { pending?: boolean }) | undefined {
    const key = keyOf(row, col);
    let input: string | undefined;
    for (const p of this.pending.values()) input = p.overlay.get(key) ?? input;
    const known = this.cells.get(key);
    if (input === undefined || input === known?.input) return known;
    return input === "" ? undefined : { input, text: input.startsWith("=") ? "…" : input.replace(/^'/, ""), kind: "TEXT", pending: true };
  }

  /** Cellules confirmées, pour la navigation et la copie. */
  filled(row: number, col: number) { return this.cell(row, col) !== undefined; }

  apply(change: Change, origin: Origin = "edit") {
    if (!this.editable || (!change.structure && change.edits.length === 0)) return;
    if (change.edits.reduce((size, e) => size + e.input.length + 25, 0) > MAX_SIZE) {
      this.notify("Rien n'a été modifié : le contenu est trop volumineux. Procédez en plusieurs fois.");
      return;
    }
    const message = { id: crypto.randomUUID(), base: this.version, ...change };
    const overlay = new Map<number, string>();
    // Une formule copiée est décalée par le serveur : sa forme finale n'est pas encore connue ici.
    if (!change.structure && origin === "edit") for (const e of change.edits) overlay.set(keyOf(e.row, e.col), e.input);
    this.pending.set(message.id, { message, origin, overlay });
    this.send(message);
  }

  undo() { this.step("undo"); }
  redo() { this.step("redo"); }

  private step(origin: "undo" | "redo") {
    if (this.pending.size > 0) {
      this.waiting.push(origin);
      return;
    }
    const change = (origin === "undo" ? this.undos : this.redos).pop();
    if (change) this.apply(change, origin);
  }

  receive(m: Incoming) {
    switch (m.type) {
      case "state":
        if (this.loaded && m.version !== this.version) this.forgetHistory();
        this.cells = new Map();
        Object.assign(this, { title: m.title, role: m.role, you: m.you, people: m.people, version: m.version, loaded: true });
        this.write(m.cells);
        // Ce qui n'a pas été confirmé avant la coupure repart ; le serveur ignore ce qu'il a déjà reçu.
        for (const p of this.pending.values()) this.send(p.message);
        break;
      case "change":
        this.version = m.version;
        if (m.structure) {
          this.move(m.structure, false);
          this.forgetHistory();
        }
        this.write(m.cells);
        break;
      case "accepted": {
        const done = this.pending.get(m.id);
        this.pending.delete(m.id);
        this.version = m.version;
        if (m.structure) this.move(m.structure, true);
        this.write(m.cells);
        if (done) this.remember(done.origin, m.undo);
        this.next();
        break;
      }
      case "refused":
        this.pending.delete(m.id);
        this.notify(m.message);
        this.next();
        break;
      case "people":
        this.people = m.people;
        break;
      case "title":
        this.title = m.title;
        break;
    }
  }

  private next() {
    if (this.pending.size === 0) {
      const origin = this.waiting.shift();
      if (origin) this.step(origin);
    }
  }

  private remember(origin: Origin, undo: Change | null) {
    if (!undo) {
      this.forgetHistory();
      return;
    }
    if (!undo.structure && undo.edits.length === 0) return;
    (origin === "undo" ? this.redos : this.undos).push(undo);
    if (origin === "edit") this.redos = [];
    if (this.undos.length > 100) this.undos.shift();
  }

  /** Quand quelqu'un d'autre déplace les lignes, les anciennes positions ne veulent plus rien dire. */
  private forgetHistory() {
    this.undos = [];
    this.redos = [];
    this.waiting = [];
  }

  private move(s: Structure, mine: boolean) {
    this.cells = moveKeys(this.cells, s);
    for (const p of this.pending.values()) p.overlay = moveKeys(p.overlay, s);
    this.onMove(s, mine);
  }

  private write(cells: WireCell[]) {
    for (const [row, col, input, text, kind] of cells) {
      if (input === "") this.cells.delete(keyOf(row, col));
      else this.cells.set(keyOf(row, col), { input, text, kind });
    }
  }
}
