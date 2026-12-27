import type { ReactNode } from "react";

export interface Mark { start: number; end: number; leaf: number }
export interface Piece { text: string; mark: boolean }

/** Découpe un texte selon ses surlignages. Le texte reste du texte : jamais de HTML venu d'un document. */
export function pieces(text: string, marks: Mark[]): Piece[] {
  const result: Piece[] = [];
  let at = 0;
  for (const m of marks) {
    if (m.start > at) result.push({ text: text.slice(at, m.start), mark: false });
    result.push({ text: text.slice(m.start, m.end), mark: true });
    at = m.end;
  }
  if (at < text.length) result.push({ text: text.slice(at), mark: false });
  return result;
}

/** first : numéro du premier surlignage dans tout le document ; active : celui sur lequel on s'est arrêté. */
export function Marked({ text, marks, first = 0, active }: { text: string; marks: Mark[]; first?: number; active?: number }): ReactNode {
  let n = first;
  return pieces(text, marks).map((p, i) => {
    if (!p.mark) return p.text;
    const number = n++;
    return <mark key={i} className={number === active ? "active" : undefined} data-mark={number}>{p.text}</mark>;
  });
}
