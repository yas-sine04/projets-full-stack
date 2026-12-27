/** Un jeu de pièces dessiné pour Roque, sur une grille de 45. */
const FOOT = "M10.5 40v-2.5c0-2.5 2.5-3.5 5-3.5h14c2.5 0 5 1 5 3.5V40z";
const shapes: Record<string, { body: string; lines?: string }> = {
  p: { body: "M22.5 8.5a5.8 5.8 0 014 10l3 1.5v2.5h-3.3c.3 5 2 8 5.3 11.5h-18c3.3-3.5 5-6.5 5.3-11.5h-3.3V20l3-1.5a5.8 5.8 0 014-10z" },
  r: { body: "M12 8h4.5v3.5h3.8V8h4.4v3.5h3.8V8H33v8.5l-3.5 3 1 11.5 2.5 3h-21l2.5-3 1-11.5-3.5-3z", lines: "M15.5 19.5h14M14.5 31h16" },
  n: { body: "M20 6.5l2 3.5c8 .8 12 7 11.5 15-.2 3.5-1 6-1 9h-19c0-6 6.5-8 7.5-13-2 1.5-4 2-6 2.5l-2.5 3.5-3.5-1-.5-3.5c1.5-3 4-5 5.5-9 .5-2 1.5-3.2 3-4z", lines: "M17 15.5l1.2-.6M11.5 23l1-.8M25.5 13c4 2.5 5.2 7 4.5 13" },
  b: { body: "M22.5 5a2.6 2.6 0 012 4.3c4 3 6.5 6.5 6.5 10.7 0 3-1.5 5.3-3.5 7l1.5 3 2 4h-17l2-4 1.5-3c-2-1.7-3.5-4-3.5-7 0-4.2 2.5-7.7 6.5-10.7a2.6 2.6 0 012-4.3z", lines: "M17.5 27h10M16 30.5h13M25.5 13l-4.5 6" },
  q: { body: "M22.5 6a2.5 2.5 0 011.5 4.5l3 9.5 4.5-7.5a2.3 2.3 0 112.5.5L32 27l-1.5 3.5 2 3.5h-20l2-3.5L13 27l-2-14a2.3 2.3 0 112.5-.5L18 20l3-9.5A2.5 2.5 0 0122.5 6z", lines: "M13.5 26.5c6-1.8 12-1.8 18 0M14.5 30.5c5.5-1.3 10.5-1.3 16 0" },
  k: { body: "M21 4h3v3h3v3h-3v3.5c1.5.5 2.5 1.8 3 3 4-2.5 9.5-.5 9.5 4.5 0 4.5-4 6.5-5 9.5l1 3.5h-20l1-3.5c-1-3-5-5-5-9.5 0-5 5.5-7 9.5-4.5.5-1.2 1.5-2.5 3-3V10h-3V7h3z", lines: "M22.5 27v-8M14 30c5.5-1.8 11.5-1.8 17 0M22.5 27c-1-5-4-7.5-7-7.5M22.5 27c1-5 4-7.5 7-7.5" },
};
export function Piece({ piece, title }: { piece: string; title?: string }) {
  const s = shapes[piece.toLowerCase()]!;
  return (
    <svg viewBox="0 0 45 45" className={piece < "a" ? "piece light" : "piece dark"} role={title ? "img" : undefined} aria-label={title} aria-hidden={title ? undefined : true}>
      <path d={s.body} /><path d={FOOT} />{s.lines && <path className="lines" d={s.lines} />}
    </svg>
  );
}
