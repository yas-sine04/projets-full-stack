/** Ce qu'il faut savoir des échecs pour les montrer. Les règles, elles, restent sur le serveur. */
export type Side = "white" | "black";
export type Letters = "fr" | "en";
export interface Move { uci: string; san: string; fen: string; left: number | null }
export interface Opening { eco: string; name: string }
export interface Seat { id: number | null; name: string; computer: boolean; rating: number | null; gain: number | null; online: boolean; left: number | null }
export interface Eval { cp?: number; mate?: number; winner?: Side; best: string | null; line: string[]; judgment?: Judgment }
export type Judgment = "slip" | "mistake" | "blunder";
export interface Report { accuracy: number; slips: number; mistakes: number; blunders: number }
export interface Analysis { evals: Eval[]; white: Report; black: Report }
export interface GameState {
  id: string; white: Seat; black: Seat; level: number | null; minutes: number | null; increment: number | null; pace: string | null; rated: boolean; start: string;
  status: "playing" | "white" | "black" | "draw" | "aborted" | "other"; reason: string | null; running: boolean; turn: Side; count: number;
  offer: Side | null; again: Side | null; rematch: string | null; legal: string[]; check: boolean; claimable: boolean; opening: Opening | null; created: number; ended: number | null;
  owner: number | null; analysing: boolean; analysed: boolean; whiteAway?: number; blackAway?: number; claimAfter: number;
}
export interface Game extends GameState { moves: Move[]; analysis: Analysis | null; tags: Record<string, string> | null }

export const START = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1";
export const other = (s: Side): Side => (s === "white" ? "black" : "white");
export const name = (square: number) => "abcdefgh"[square % 8]! + (Math.floor(square / 8) + 1);
export const square = (n: string) => n.charCodeAt(0) - 97 + (n.charCodeAt(1) - 49) * 8;

/** Les 64 cases, de a1 à h8 ; une majuscule est une pièce blanche. */
export function squares(fen: string): (string | null)[] {
  const out: (string | null)[] = Array(64).fill(null);
  fen.split(" ")[0]!.split("/").forEach((row, r) => { let c = 0; for (const x of row) { if (x >= "1" && x <= "8") c += +x; else { out[(7 - r) * 8 + c] = x; c++; } } });
  return out;
}
export const turnOf = (fen: string): Side => (fen.split(" ")[1] === "b" ? "black" : "white");
export const sideOf = (piece: string): Side => (piece < "a" ? "white" : "black");
export const king = (fen: string, side: Side) => squares(fen).indexOf(side === "white" ? "K" : "k");

/** Une pièce à l'écran garde son identité d'une position à l'autre, pour glisser au lieu de sauter. */
export interface Placed { key: number; piece: string; at: number }
let keys = 0;
export function follow(before: Placed[], fen: string): Placed[] {
  const wanted = squares(fen), out: Placed[] = [], left = new Set(before);
  for (const p of before) if (wanted[p.at] === p.piece) { out.push(p); wanted[p.at] = null; left.delete(p); }
  wanted.forEach((piece, at) => {
    if (!piece) return;
    const far = (p: Placed) => Math.max(Math.abs((p.at % 8) - (at % 8)), Math.abs((p.at >> 3) - (at >> 3)));
    const from = [...left].filter((p) => p.piece === piece).sort((a, b) => far(a) - far(b))[0];
    if (from) left.delete(from);
    out.push({ key: from?.key ?? ++keys, piece, at });
  });
  return out.sort((a, b) => a.key - b.key);
}

const WORTH: Record<string, number> = { p: 1, n: 3, b: 3, r: 5, q: 9 };
/** Les pièces que chaque camp a en trop, et l'écart de points. */
export function balance(fen: string, side: Side) {
  let points = 0;
  const count: Record<string, number> = {};
  for (const p of squares(fen)) if (p && WORTH[p.toLowerCase()]) { const k = p.toLowerCase(), sign = sideOf(p) === side ? 1 : -1; points += sign * WORTH[k]!; count[k] = (count[k] ?? 0) + sign; }
  return { points, extra: ["q", "r", "b", "n", "p"].flatMap((k) => Array<string>(Math.max(0, count[k] ?? 0)).fill(k)) };
}

const FRENCH: Record<string, string> = { K: "R", Q: "D", R: "T", B: "F", N: "C" };
export const written = (san: string, letters: Letters) => (letters === "en" ? san : san.replace(/[KQRBN]/g, (x) => FRENCH[x]!));
export const PIECES: Record<string, string> = { p: "pion", n: "cavalier", b: "fou", r: "tour", q: "dame", k: "roi" };
const feminine = "rq";
export const pieceName = (p: string) => `${PIECES[p.toLowerCase()]} ${sideOf(p) === "white" ? (feminine.includes(p.toLowerCase()) ? "blanche" : "blanc") : feminine.includes(p.toLowerCase()) ? "noire" : "noir"}`;

/** Comprend un coup tapé au clavier : Cf3, exd5, O-O, e8=D ou e2e4. */
export function typed(text: string, fen: string, legal: string[], letters: Letters): string | null {
  const t = text.trim().replace(/[+#!?=x\s:-]/g, "");
  if (!t) return null;
  if (legal.includes(t.toLowerCase())) return t.toLowerCase();
  const board = squares(fen), kingAt = king(fen, turnOf(fen));
  if (/^[o0]{2,3}$/i.test(t)) { const to = name(kingAt + (t.length === 2 ? 2 : -2)); return legal.find((u) => u === name(kingAt) + to) ?? null; }
  const from: Record<string, string> = letters === "fr" ? { R: "k", D: "q", T: "r", F: "b", C: "n" } : { K: "k", Q: "q", R: "r", B: "b", N: "n" };
  const m = /^([A-Z]?)([a-h]?)([1-8]?)([a-h][1-8])([A-Za-z]?)$/.exec(t);
  if (!m || (m[1] && !from[m[1]])) return null;
  const piece = m[1] ? from[m[1]]! : "p", promotion = m[5] ? from[m[5].toUpperCase()] : "";
  if (promotion === undefined) return null;
  const found = legal.filter((u) => board[square(u)]?.toLowerCase() === piece && u.slice(2, 4) === m[4] && (!m[2] || u[0] === m[2]) && (!m[3] || u[1] === m[3]) && (u.slice(4) === promotion || (!promotion && u[4] === "q")));
  return found.length === 1 ? found[0]! : null;
}

/** Trois minutes : 3:00. Sous vingt secondes, les dixièmes. */
export function clock(ms: number) {
  const t = Math.max(0, ms);
  if (t < 20_000) return `0:${(Math.floor(t / 100) / 10).toFixed(1).padStart(4, "0")}`;
  const s = Math.ceil(t / 1000), h = Math.floor(s / 3600), m = Math.floor(s / 60) % 60, r = String(s % 60).padStart(2, "0");
  return h ? `${h}:${String(m).padStart(2, "0")}:${r}` : `${m}:${r}`;
}
export const tempo = (minutes: number | null, increment: number | null) => (minutes === null ? "Sans pendule" : `${minutes === 0.25 ? "¼" : minutes === 0.5 ? "½" : String(minutes).replace(".", ",")}+${increment}`);
export const PACES: Record<string, string> = { bullet: "Bullet", blitz: "Blitz", rapide: "Rapide" };

/** Les chances des blancs, de 0 à 100. La même courbe que le serveur. */
export const chances = (e: Eval) => (e.winner ? (e.winner === "white" ? 100 : 0) : 100 / (1 + Math.exp(-0.00368208 * (e.cp ?? 0))));
export const score = (e: Eval) => (e.winner ? (e.mate ? `Mat en ${Math.abs(e.mate)}` : "Mat") : `${(e.cp ?? 0) > 0 ? "+" : (e.cp ?? 0) < 0 ? "−" : ""}${(Math.abs(e.cp ?? 0) / 100).toFixed(1).replace(".", ",")}`);
export const JUDGMENTS: Record<Judgment, { label: string; mark: string }> = { slip: { label: "Imprécision", mark: "?!" }, mistake: { label: "Erreur", mark: "?" }, blunder: { label: "Gaffe", mark: "??" } };

export function verdict(g: { status: string; reason: string | null }): string {
  const who = g.status === "white" ? "Les blancs gagnent" : g.status === "black" ? "Les noirs gagnent" : g.status === "draw" ? "Partie nulle" : g.status === "aborted" ? "Partie annulée" : "Résultat inconnu";
  const why: Record<string, string> = { mate: "par mat", resign: "par abandon", time: g.status === "draw" ? "au temps, faute de matériel" : "au temps", away: g.status === "draw" ? "adversaire parti, faute de matériel" : "adversaire parti", stalemate: "par pat", material: "faute de matériel", seventyfive: "75 coups sans progrès", fifty: "50 coups sans progrès", repetition: "par répétition", agreement: "d'un commun accord" };
  return g.reason && why[g.reason] ? `${who}, ${why[g.reason]}` : who;
}
export const RESULTS: Record<string, string> = { white: "1-0", black: "0-1", draw: "½-½", aborted: "annulée", other: "*" };
