import { type KeyboardEvent, type PointerEvent, useLayoutEffect, useMemo, useRef, useState, useSyncExternalStore } from "react";
import { format, full, ticks, timeTicks } from "./format";

export interface Line { name: string; points: [number, number][]; slot: number }

// L'instant pointé est le même sur tous les graphiques de la page : on lit d'un coup ce qui s'est passé en même temps.
let pointed: number | null = null;
const listeners = new Set<() => void>();
function point(t: number | null) { if (pointed !== t) { pointed = t; listeners.forEach((l) => l()); } }
const usePointed = () => useSyncExternalStore((l) => { listeners.add(l); return () => listeners.delete(l); }, () => pointed);

const HEIGHT = 230, TOP = 12, BOTTOM = 26, RIGHT = 14;
export const colour = (slot: number) => (slot < 8 ? `c${slot + 1}` : "c0");

interface Props { title: string; lines: Line[]; from: number; to: number; step: number; unit: string; stacked: boolean; limit: number | null; onZoom?: (from: number, to: number) => void }

export function Chart({ title, lines, from, to, step, unit, stacked, limit, onZoom }: Props) {
  const box = useRef<HTMLDivElement>(null);
  const [width, setWidth] = useState(600);
  const [hidden, setHidden] = useState<ReadonlySet<string>>(new Set());
  const [inside, setInside] = useState(false);
  const [drag, setDrag] = useState<{ a: number; b: number }>();
  const [table, setTable] = useState(false);
  const at = usePointed();
  useLayoutEffect(() => {
    const o = new ResizeObserver(([e]) => setWidth(Math.max(200, Math.round(e!.contentRect.width))));
    o.observe(box.current!);
    return () => o.disconnect();
  }, []);

  const view = useMemo(() => {
    const shown = lines.filter((l) => !hidden.has(l.name)), under = new Map<number, number>();
    const drawn = shown.map((line) => ({
      line,
      points: line.points.map(([t, v]): [number, number, number] => {
        if (!stacked) return [t, v, 0];
        const base = under.get(t) ?? 0, top = base + (Number.isFinite(v) ? v : 0);
        under.set(t, top);
        return [t, top, base];
      }),
    }));
    let min = Infinity, max = -Infinity;
    for (const { points } of drawn) for (const [, v] of points) if (Number.isFinite(v)) { min = Math.min(min, v); max = Math.max(max, v); }
    if (min === Infinity) { min = 0; max = 1; }
    if (limit !== null) { max = Math.max(max, limit); min = Math.min(min, limit); }
    // Partir de zéro, sauf quand ce serait écraser toute la variation en haut.
    if (min > 0 && (stacked || min < max * 0.6)) min = 0;
    const marks = ticks(min, max);
    return { shown, drawn, marks, low: marks[0]!, high: marks.at(-1)! };
  }, [lines, hidden, stacked, limit]);

  const texts = view.marks.map((m) => format(m, unit)), LEFT = Math.min(110, 14 + 7.4 * Math.max(...texts.map((t) => t.length)));
  const x = (t: number) => LEFT + ((t - from) / (to - from || 1)) * (width - LEFT - RIGHT), y = (v: number) => TOP + (1 - (v - view.low) / (view.high - view.low || 1)) * (HEIGHT - TOP - BOTTOM);
  const path = (points: [number, number, number][]) => {
    let d = "", previous = -Infinity;
    for (const [t, v] of points) {
      if (!Number.isFinite(v)) { previous = -Infinity; continue; }
      // Un trou dans les mesures reste un trou : le relier inventerait des valeurs.
      d += `${t - previous > step * 1500 ? "M" : "L"}${x(t).toFixed(1)} ${y(v).toFixed(1)}`;
      previous = t;
    }
    return d;
  };
  const areas = (points: [number, number, number][]) => {
    const runs: [number, number, number][][] = [];
    for (const p of points) { const last = runs.at(-1)?.at(-1); if (last && p[0] - last[0] <= step * 1500) runs.at(-1)!.push(p); else runs.push([p]); }
    return runs.filter((r) => r.length > 1).map((r) => `M${r.map(([t, v]) => `${x(t).toFixed(1)} ${y(v).toFixed(1)}`).join("L")}L${r.toReversed().map(([t, , b]) => `${x(t).toFixed(1)} ${y(b).toFixed(1)}`).join("L")}Z`).join("");
  };
  const alone = (points: [number, number, number][]) => points.filter(([t, v], i) => Number.isFinite(v) && !(points[i - 1] && t - points[i - 1]![0] <= step * 1500) && !(points[i + 1] && points[i + 1]![0] - t <= step * 1500));

  const time = (e: PointerEvent) => { const px = e.clientX - box.current!.getBoundingClientRect().left; return Math.min(to, Math.max(from, from + ((px - LEFT) / (width - LEFT - RIGHT)) * (to - from))); };
  const snap = (t: number) => Math.min(to, from + Math.round((t - from) / (step * 1000)) * step * 1000);
  const move = (e: PointerEvent) => { const t = time(e); point(snap(t)); if (drag) setDrag({ ...drag, b: t }); };
  const up = () => { if (drag && Math.abs(x(drag.b) - x(drag.a)) > 12) onZoom?.(Math.round(Math.min(drag.a, drag.b)), Math.round(Math.max(drag.a, drag.b))); setDrag(undefined); };
  const keys = (e: KeyboardEvent) => {
    if (e.key !== "ArrowLeft" && e.key !== "ArrowRight") return;
    e.preventDefault();
    setInside(true);
    point(snap(Math.min(to, Math.max(from, (at ?? to) + (e.key === "ArrowLeft" ? -1 : 1) * step * 1000 * (e.shiftKey ? 10 : 1)))));
  };
  const cursor = at !== null && at >= from && at <= to ? at : null;
  const near = (points: [number, number][]) => points.find(([t]) => Math.abs(t - cursor!) <= step * 500)?.[1];
  const readings = cursor === null ? [] : view.shown.map((line) => ({ line, value: near(line.points) })).filter((r) => r.value !== undefined);
  if (!stacked) readings.sort((a, b) => b.value! - a.value!); else readings.reverse();
  const last = (l: Line) => { const p = l.points.at(-1); return p && p[0] >= to - step * 1500 ? format(p[1], unit) : "–"; };

  if (table) return <><div className="scroll"><table className="values"><caption className="sr">{title}</caption><thead><tr><th scope="col">Heure</th>{lines.map((l) => <th scope="col" key={l.name}>{l.name}</th>)}</tr></thead>
    <tbody>{[...new Set(lines.flatMap((l) => l.points.map(([t]) => t)))].sort((a, b) => b - a).slice(0, 300).map((t) => <tr key={t}><th scope="row">{full(t)}</th>{lines.map((l) => { const v = l.points.find((p) => p[0] === t)?.[1]; return <td key={l.name}>{v === undefined ? "–" : format(v, unit)}</td>; })}</tr>)}</tbody></table></div><p><button className="link" onClick={() => setTable(false)}>Revenir au graphique</button></p></>;

  return (
    <div className="chart">
      <div className="plot" ref={box} tabIndex={0} role="group" aria-label={`${title}. Flèches gauche et droite pour lire les valeurs.`} onKeyDown={keys} onBlur={() => { setInside(false); point(null); }}
        onPointerEnter={() => setInside(true)} onPointerLeave={() => { setInside(false); setDrag(undefined); point(null); }} onPointerMove={move} onPointerUp={up}
        onPointerDown={(e) => { if (onZoom && e.pointerType === "mouse" && e.button === 0) { const t = time(e); setDrag({ a: t, b: t }); } }}>
        <svg width={width} height={HEIGHT} aria-hidden="true">
          {view.marks.map((m, i) => <g key={m}><line className="grid" x1={LEFT} x2={width - RIGHT} y1={y(m)} y2={y(m)} /><text x={LEFT - 8} y={y(m) + 4} textAnchor="end">{texts[i]}</text></g>)}
          {timeTicks(from, to, Math.max(2, Math.floor((width - LEFT) / 80))).map(({ t, text }) => <g key={t}><line className="grid" x1={x(t)} x2={x(t)} y1={TOP} y2={HEIGHT - BOTTOM} />{x(t) < width - 22 && x(t) > LEFT + 10 && <text x={x(t)} y={HEIGHT - 8} textAnchor="middle">{text}</text>}</g>)}
          {view.drawn.toReversed().map(({ line, points }) => <g key={line.name} className={colour(line.slot)}>{stacked && <path className="area" d={areas(points)} />}<path className={stacked ? "line edge" : "line"} d={path(points)} />{alone(points).map(([t, v]) => <circle key={t} className="dot" cx={x(t)} cy={y(v)} r={3} />)}</g>)}
          {limit !== null && <g className="limit"><line x1={LEFT} x2={width - RIGHT} y1={y(limit)} y2={y(limit)} /><text x={width - RIGHT} y={y(limit) - 6} textAnchor="end">seuil {format(limit, unit)}</text></g>}
          {drag && <rect className="zoom" x={Math.min(x(drag.a), x(drag.b))} width={Math.abs(x(drag.b) - x(drag.a))} y={TOP} height={HEIGHT - TOP - BOTTOM} />}
          {cursor !== null && <><line className="cursor" x1={x(cursor)} x2={x(cursor)} y1={TOP} y2={HEIGHT - BOTTOM} />
            {view.drawn.map(({ line, points }) => { const p = points.find(([t]) => Math.abs(t - cursor) <= step * 500); return p && Number.isFinite(p[1]) && <circle key={line.name} className={`dot ring ${colour(line.slot)}`} cx={x(p[0])} cy={y(p[1])} r={4.5} />; })}</>}
        </svg>
        {inside && cursor !== null && readings.length > 0 && <div className={x(cursor) > width / 2 ? "tip before" : "tip"} style={x(cursor) > width / 2 ? { right: width - x(cursor) + 12 } : { left: x(cursor) + 12 }} role="status">
          <p>{full(cursor)}</p><ul>{readings.slice(0, 12).map(({ line, value }) => <li key={line.name} className={colour(line.slot)}><i className="key" /><strong>{format(value!, unit)}</strong> <span>{line.name}</span></li>)}</ul>{readings.length > 12 && <p>et {readings.length - 12} autres</p>}</div>}
      </div>
      <div className="legend">
        {lines.length > 1 && <ul>{lines.slice(0, 24).map((l) => <li key={l.name}><button className={`plain ${colour(l.slot)}`} aria-pressed={!hidden.has(l.name)} title={hidden.has(l.name) ? "Montrer" : "Cacher"} onClick={() => setHidden((h) => { const n = new Set(h); if (!n.delete(l.name)) n.add(l.name); return n; })}><i className={stacked ? "key box" : "key"} />{l.name}<b>{last(l)}</b></button></li>)}{lines.length > 24 && <li>et {lines.length - 24} autres</li>}</ul>}
        <button className="link" onClick={() => setTable(true)}>Voir les valeurs</button>
      </div>
    </div>
  );
}

export function Bars({ lines, unit, limit }: { lines: Line[]; unit: string; limit: number | null }) {
  const rows = lines.map((l) => ({ name: l.name, value: l.points.at(-1)?.[1] ?? NaN })).sort((a, b) => b.value - a.value).slice(0, 20), top = Math.max(...rows.map((r) => (Number.isFinite(r.value) ? Math.abs(r.value) : 0)), 1e-12);
  return <ul className="bars">{rows.map((r) => <li key={r.name}><span>{r.name}</span><b>{format(r.value, unit)}{limit !== null && r.value > limit && <em>au-dessus du seuil</em>}</b><i><i style={{ width: `${Number.isFinite(r.value) ? (Math.abs(r.value) / top) * 100 : 0}%` }} /></i></li>)}</ul>;
}

export function Stat({ line, unit, limit, from, to }: { line: Line; unit: string; limit: number | null; from: number; to: number }) {
  const value = line.points.at(-1)?.[1] ?? NaN, seen = line.points.filter(([, v]) => Number.isFinite(v)), min = Math.min(...seen.map((p) => p[1]), 0), max = Math.max(...seen.map((p) => p[1]), min + 1e-12);
  return <div className="stat"><p className="big">{format(value, unit)}</p>{limit !== null && <p className={value > limit ? "over" : "muted"}>{value > limit ? `▲ Au-dessus du seuil de ${format(limit, unit)}` : `Seuil : ${format(limit, unit)}`}</p>}
    <svg viewBox="0 0 300 40" preserveAspectRatio="none" aria-hidden="true"><path d={seen.map(([t, v], i) => `${i ? "L" : "M"}${(((t - from) / (to - from || 1)) * 300).toFixed(1)} ${(38 - ((v - min) / (max - min)) * 36).toFixed(1)}`).join("")} /></svg></div>;
}
