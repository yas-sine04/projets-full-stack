import { type KeyboardEvent, type PointerEvent, useEffect, useRef, useState } from "react";
import { follow, king, name, type Placed, pieceName, type Side, sideOf, square, squares, turnOf } from "./chess";
import { Piece } from "./Pieces";

interface Props {
  fen: string; view: Side; last?: string; check?: boolean;
  /** Les coups permis ; vide : on regarde. */
  legal?: string[]; play?: (uci: string) => void;
  /** Le camp qui peut préparer un coup pendant que l'autre réfléchit. */
  ahead?: Side; planned?: string | null; plan?: (uci: string | null) => void;
  arrow?: string | null; label?: string;
}
/** L'échiquier : on clique, on glisse, ou l'on se déplace avec les flèches du clavier. */
export function Board({ fen, view, last, check, legal = [], play, ahead, planned, plan, arrow, label = "Échiquier" }: Props) {
  const pieces = useRef<{ fen: string; list: Placed[] }>({ fen: "", list: [] });
  if (pieces.current.fen !== fen) pieces.current = { fen, list: follow(pieces.current.list, fen) };
  const box = useRef<HTMLDivElement>(null);
  const [from, setFrom] = useState<number | null>(null);
  const [focus, setFocus] = useState(square("e2"));
  const [drag, setDrag] = useState<{ from: number; x: number; y: number; over: number } | null>(null);
  const [choose, setChoose] = useState<{ from: number; to: number } | null>(null);
  const pressed = useRef<{ at: number; x: number; y: number; was: boolean } | null>(null);
  useEffect(() => { setFrom(null); setDrag(null); setChoose(null); }, [fen]);

  const board = squares(fen), turn = turnOf(fen);
  const mine = (s: number) => board[s] !== null && (play && legal.length ? sideOf(board[s]!) === turn : ahead !== undefined && sideOf(board[s]!) === ahead);
  const targets = from === null ? [] : legal.filter((u) => u.startsWith(name(from))).map((u) => square(u.slice(2)));
  const spot = (s: number) => ({ x: view === "white" ? s % 8 : 7 - (s % 8), y: view === "white" ? 7 - (s >> 3) : s >> 3 });

  const attempt = (a: number, b: number) => {
    if (a === b) return;
    const u = name(a) + name(b);
    if (!legal.length && ahead) { plan?.(u); setFrom(null); return; }
    const found = legal.filter((x) => x.startsWith(u));
    if (found.length > 1) { setChoose({ from: a, to: b }); setFrom(null); return; }
    if (found.length) { play?.(u); setFrom(null); }
    else setFrom(mine(b) ? b : null);
  };
  const pick = (s: number) => {
    if (planned) plan?.(null);
    if (from !== null && from !== s) attempt(from, s);
    else setFrom(from === s ? null : mine(s) ? s : null);
  };
  const at = (e: { clientX: number; clientY: number }) => {
    const r = box.current!.getBoundingClientRect(), x = Math.floor(((e.clientX - r.left) / r.width) * 8), y = Math.floor(((e.clientY - r.top) / r.height) * 8);
    return x < 0 || y < 0 || x > 7 || y > 7 ? -1 : view === "white" ? (7 - y) * 8 + x : y * 8 + 7 - x;
  };
  const down = (e: PointerEvent) => {
    if (e.button !== 0 || choose) return;
    const s = at(e);
    if (s < 0 || !mine(s)) return;
    pressed.current = { at: s, x: e.clientX, y: e.clientY, was: from === s };
    box.current!.setPointerCapture(e.pointerId);
  };
  const slide = (e: PointerEvent) => {
    const p = pressed.current;
    if (!p || (!drag && Math.hypot(e.clientX - p.x, e.clientY - p.y) < 5)) return;
    const r = box.current!.getBoundingClientRect();
    setFrom(p.at);
    setDrag({ from: p.at, x: ((e.clientX - r.left) / r.width) * 8 - 0.5, y: ((e.clientY - r.top) / r.height) * 8 - 0.5, over: at(e) });
  };
  const moved = useRef(false);
  const release = (e: PointerEvent) => {
    const p = pressed.current;
    pressed.current = null;
    moved.current = drag !== null;
    if (!p || !drag) return;
    const s = at(e);
    setDrag(null);
    if (s >= 0 && s !== p.at) attempt(p.at, s);
  };
  // Avec la capture du pointeur, le clic arrive sur l'échiquier : on retrouve la case d'après l'endroit. Au clavier, d'après le bouton.
  const click = (e: React.MouseEvent) => {
    if (moved.current) { moved.current = false; return; }
    if (choose) { setChoose(null); return; }
    const s = e.detail === 0 ? focus : at(e);
    if (s >= 0) { setFocus(s); pick(s); }
  };
  const keys = (e: KeyboardEvent) => {
    const step = ({ ArrowUp: [0, 1], ArrowDown: [0, -1], ArrowRight: [1, 0], ArrowLeft: [-1, 0] } as Record<string, [number, number]>)[e.key];
    if (e.key === "Escape") { setFrom(null); plan?.(null); setChoose(null); return; }
    if (!step) return;
    e.preventDefault();
    e.stopPropagation();
    const f = view === "white" ? 1 : -1, c = (focus % 8) + step[0] * f, r = (focus >> 3) + step[1] * f;
    if (c < 0 || c > 7 || r < 0 || r > 7) return;
    setFocus(r * 8 + c);
    box.current!.querySelector<HTMLElement>(`[data-square="${name(r * 8 + c)}"]`)!.focus();
  };

  const order = Array.from({ length: 64 }, (_, i) => (view === "white" ? (7 - (i >> 3)) * 8 + (i % 8) : (i >> 3) * 8 + 7 - (i % 8)));
  const lit = new Set(last ? [square(last), square(last.slice(2))] : []), waiting = new Set(planned ? [square(planned), square(planned.slice(2))] : []);
  const danger = check ? king(fen, turn) : -1;
  const active = Boolean(play && legal.length) || ahead !== undefined;
  return (
    <div className={`board${active ? " active" : ""}`} ref={box} role="group" aria-label={label} onPointerDown={down} onPointerMove={slide} onPointerUp={release} onPointerCancel={() => { pressed.current = null; setDrag(null); }} onClick={click} onKeyDown={keys}>
      {order.map((s, i) => {
        const cls = [(s + (s >> 3)) % 2 ? "light" : "dark", lit.has(s) && "last", waiting.has(s) && "planned", s === from && "from", s === danger && "danger", drag?.over === s && "over"].filter(Boolean).join(" ");
        return (
          <button type="button" key={s} data-square={name(s)} className={cls} tabIndex={s === focus ? 0 : -1} onFocus={() => setFocus(s)} aria-label={`${name(s)}${board[s] ? `, ${pieceName(board[s]!)}` : ""}${targets.includes(s) ? ", coup possible" : ""}`} aria-pressed={s === from || undefined}>
            {i % 8 === 0 && <i className="rank" aria-hidden="true">{(s >> 3) + 1}</i>}{i > 55 && <i className="file" aria-hidden="true">{"abcdefgh"[s % 8]}</i>}
            {targets.includes(s) && <b className={board[s] ? "take" : "dot"} aria-hidden="true" />}
          </button>
        );
      })}
      <div className="pieces" aria-hidden="true">
        {pieces.current.list.map((p) => {
          const held = drag?.from === p.at, { x, y } = held ? drag! : spot(p.at);
          return <span key={p.key} className={held ? "held" : ""} style={{ transform: `translate(${x * 100}%, ${y * 100}%)` }}><Piece piece={p.piece} /></span>;
        })}
      </div>
      {arrow && <Arrow from={spot(square(arrow))} to={spot(square(arrow.slice(2)))} />}
      {choose && (
        <div className="promotion" style={{ left: `${spot(choose.to).x * 12.5}%`, [spot(choose.to).y === 0 ? "top" : "bottom"]: 0 }} role="group" aria-label="Promotion" onPointerDown={(e) => e.stopPropagation()} onClick={(e) => e.stopPropagation()}>
          {["q", "n", "r", "b"].map((k, i) => { const p = turn === "white" ? k.toUpperCase() : k; return <button type="button" key={k} autoFocus={i === 0} aria-label={pieceName(p)} onClick={() => { play?.(name(choose.from) + name(choose.to) + k); setChoose(null); }}><Piece piece={p} /></button>; })}
        </div>
      )}
    </div>
  );
}
function Arrow({ from, to }: { from: { x: number; y: number }; to: { x: number; y: number } }) {
  const dx = to.x - from.x, dy = to.y - from.y, n = Math.hypot(dx, dy) || 1, ex = to.x + 0.5 - (dx / n) * 0.42, ey = to.y + 0.5 - (dy / n) * 0.42;
  const px = -dy / n, py = dx / n, tx = to.x + 0.5 - (dx / n) * 0.08, ty = to.y + 0.5 - (dy / n) * 0.08;
  return <svg className="arrow" viewBox="0 0 8 8" aria-hidden="true"><path d={`M${from.x + 0.5} ${from.y + 0.5}L${ex} ${ey}`} /><path className="tip" d={`M${tx} ${ty}L${ex + px * 0.22} ${ey + py * 0.22}L${ex - px * 0.22} ${ey - py * 0.22}z`} /></svg>;
}

/** Une petite position, pour les listes. */
export function Mini({ fen, last, view = "white" }: { fen: string; last?: string; view?: Side }) {
  const board = squares(fen), lit = last ? [square(last), square(last.slice(2))] : [];
  return (
    <span className="mini" aria-hidden="true">
      {Array.from({ length: 64 }, (_, i) => { const s = view === "white" ? (7 - (i >> 3)) * 8 + (i % 8) : (i >> 3) * 8 + 7 - (i % 8); return <span key={i} className={`${(s + (s >> 3)) % 2 ? "light" : "dark"}${lit.includes(s) ? " last" : ""}`}>{board[s] && <Piece piece={board[s]!} />}</span>; })}
    </span>
  );
}
