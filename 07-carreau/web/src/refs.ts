/** Dimensions de la feuille, identiques à celles du serveur. */
export const ROWS = 2000;
export const COLS = 52;

export interface Point { row: number; col: number }
export interface Box { top: number; left: number; bottom: number; right: number }
export interface Structure { axis: "ROW" | "COL"; insert: boolean; index: number; count: number }

export const keyOf = (row: number, col: number) => row * COLS + col;
export const pointOf = (key: number): Point => ({ row: Math.floor(key / COLS), col: key % COLS });

export function columnName(col: number): string {
  let name = "";
  for (let c = col; c >= 0; c = Math.floor(c / 26) - 1) name = String.fromCharCode(65 + (c % 26)) + name;
  return name;
}
export const cellName = (p: Point) => columnName(p.col) + (p.row + 1);

export const boxOf = (a: Point, b: Point): Box => ({
  top: Math.min(a.row, b.row), left: Math.min(a.col, b.col), bottom: Math.max(a.row, b.row), right: Math.max(a.col, b.col),
});
export const boxName = (b: Box) => {
  const from = cellName({ row: b.top, col: b.left });
  const to = cellName({ row: b.bottom, col: b.right });
  return from === to ? from : `${from}:${to}`;
};
export const inBox = (b: Box, row: number, col: number) => row >= b.top && row <= b.bottom && col >= b.left && col <= b.right;
export const clampPoint = (p: Point): Point => ({ row: Math.min(ROWS - 1, Math.max(0, p.row)), col: Math.min(COLS - 1, Math.max(0, p.col)) });

/** Nouvelle position d'une cellule, ou undefined si elle a disparu. */
export function movePoint(p: Point, s: Structure): Point | undefined {
  const rows = s.axis === "ROW";
  const at = rows ? p.row : p.col;
  if (at < s.index) return p;
  if (!s.insert && at < s.index + s.count) return undefined;
  const to = at + (s.insert ? s.count : -s.count);
  if (to >= (rows ? ROWS : COLS)) return undefined;
  return rows ? { row: to, col: p.col } : { row: p.row, col: to };
}

export function moveKeys<T>(map: Map<number, T>, s: Structure): Map<number, T> {
  const moved = new Map<number, T>();
  for (const [key, value] of map) {
    const to = movePoint(pointOf(key), s);
    if (to) moved.set(keyOf(to.row, to.col), value);
  }
  return moved;
}

/** Vrai si une référence peut être insérée à cet endroit d'une formule : juste après « = », un opérateur, « ( » ou « ; ». */
export const expectsRef = (formula: string, caret: number) => /^=(.*[-=+*/^&<>(;:])?\s*$/s.test(formula.slice(0, caret));
