import { type PointerEvent, useEffect, useMemo, useRef, useState } from "react";
import { type Box, boxOf, fit, place, project, unproject, type View, zoom } from "./geo";
import { query } from "./lib";
import { useNetwork } from "./network";
import type { Journey, Point, Station } from "./types";

const RAIL = new Set(["TRAM", "METRO", "TRAIN"]);
const path = (points: [number, number][]) => points.map(([x, y], i) => `${i ? "L" : "M"}${x} ${y}`).join("");

export interface Picked { place: string; name: string }

/**
 * Le plan du réseau, dessiné à partir des seuls horaires : aucun service de cartes extérieur.
 * Tout ce qu'il permet se fait aussi au clavier, par les champs de recherche.
 */
export function NetworkMap({ journey, ends, pick }: { journey?: Journey; ends: Point[]; pick: (role: "from" | "to", place: string) => void }) {
  const { atlas } = useNetwork();
  const holder = useRef<HTMLDivElement>(null);
  const [size, setSize] = useState<{ w: number; h: number }>();
  const [view, setView] = useState<View>();
  const [menu, setMenu] = useState<{ x: number; y: number; name: string; place: string; station?: Station }>();
  const pointers = useRef(new Map<number, { x: number; y: number }>());
  const moved = useRef(0);

  const drawn = useMemo(() => atlas.lines.map((l) => ({ line: l, d: l.paths.map((p) => path(Array.from({ length: p.length / 2 }, (_, i) => project(p[2 * i]!, p[2 * i + 1]!)))).join("") })).sort((a, b) => Number(RAIL.has(a.line.mode)) - Number(RAIL.has(b.line.mode))), [atlas]);
  const stations = useMemo(() => atlas.stations.map((s) => ({ station: s, at: project(s.lat, s.lon), rail: s.lines.some((l) => RAIL.has(atlas.lines[l]!.mode)) })).sort((a, b) => Number(b.rail) - Number(a.rail) || b.station.lines.length - a.station.lines.length), [atlas]);
  const whole = useMemo(() => {
    // Cadre l'essentiel : un arrêt isolé au loin ne doit pas réduire la ville à un point.
    const lat = atlas.stations.map((s) => s.lat).sort((a, b) => a - b), lon = atlas.stations.map((s) => s.lon).sort((a, b) => a - b);
    const cut = atlas.stations.length > 200 ? 0.08 : 0;
    const at = (list: number[], part: number) => list[Math.round((list.length - 1) * part)]!;
    return boxOf([{ lat: at(lat, cut), lon: at(lon, cut) }, { lat: at(lat, 1 - cut), lon: at(lon, 1 - cut) }]);
  }, [atlas]);

  useEffect(() => {
    const watch = new ResizeObserver(([e]) => setSize({ w: e!.contentRect.width, h: e!.contentRect.height }));
    watch.observe(holder.current!);
    return () => watch.disconnect();
  }, []);
  const shown = JSON.stringify([journey?.depart, journey?.arrive, ends.map((e) => [e.lat, e.lon])]);
  useEffect(() => {
    if (!size) return;
    const points = journey ? journey.legs.flatMap((l) => [l.from, l.to, ...l.calls]) : ends.length > 1 ? ends : [];
    setView(fit(points.length ? boxOf(points) : whole, size.w, size.h, 40));
    setMenu(undefined);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [size, whole, shown]);

  const least = size ? fit(whole, size.w, size.h).scale / 6 : 1;
  const turn = (factor: number, x: number, y: number) => { setMenu(undefined); setView((v) => v && zoom(v, factor, x, y, least, 1_500_000)); };
  const turner = useRef(turn);
  turner.current = turn;
  useEffect(() => {
    const element = holder.current!;
    const wheel = (e: WheelEvent) => { e.preventDefault(); const r = element.getBoundingClientRect(); turner.current(Math.exp(-e.deltaY * (e.deltaMode ? 0.05 : 0.0015)), e.clientX - r.left, e.clientY - r.top); };
    element.addEventListener("wheel", wheel, { passive: false });
    return () => element.removeEventListener("wheel", wheel);
  }, []);

  function down(e: PointerEvent<SVGSVGElement>) {
    e.currentTarget.setPointerCapture(e.pointerId);
    if (pointers.current.size === 0) moved.current = 0;
    pointers.current.set(e.pointerId, { x: e.clientX, y: e.clientY });
  }
  function move(e: PointerEvent) {
    const old = pointers.current.get(e.pointerId);
    if (!old || !view) return;
    const here = { x: e.clientX, y: e.clientY };
    moved.current += Math.hypot(here.x - old.x, here.y - old.y);
    const other = [...pointers.current].find(([id]) => id !== e.pointerId)?.[1];
    pointers.current.set(e.pointerId, here);
    if (moved.current < 5) return;
    if (other) {
      const r = holder.current!.getBoundingClientRect();
      turn(Math.hypot(here.x - other.x, here.y - other.y) / Math.max(1, Math.hypot(old.x - other.x, old.y - other.y)), (here.x + other.x) / 2 - r.left, (here.y + other.y) / 2 - r.top);
    } else {
      setMenu(undefined);
      setView((v) => v && { ...v, x: v.x - (here.x - old.x) / v.scale, y: v.y - (here.y - old.y) / v.scale });
    }
  }
  function up(e: PointerEvent) {
    if (!pointers.current.delete(e.pointerId) || pointers.current.size > 0 || moved.current >= 5 || !view || e.type !== "pointerup") return;
    const r = holder.current!.getBoundingClientRect();
    const px = e.clientX - r.left, py = e.clientY - r.top;
    let near: { station: Station; far: number } | undefined;
    for (const s of visible) { const far = Math.hypot(s.x - px, s.y - py); if (far < 16 && far < (near?.far ?? Infinity)) near = { station: s.station, far }; }
    const [lat, lon] = unproject(view.x + px / view.scale, view.y + py / view.scale);
    setMenu(near ? { x: px, y: py, name: near.station.name, station: near.station, place: `stop:${near.station.id}` } : { x: px, y: py, name: "Ce point de la carte", place: `${lat.toFixed(5)},${lon.toFixed(5)}` });
  }

  const visible = useMemo(() => {
    if (!view || !size) return [];
    const dense = atlas.stations.length > 150 && view.scale < 9_000;
    return stations.filter((s) => s.rail || !dense).map((s) => ({ ...s, x: (s.at[0] - view.x) * view.scale, y: (s.at[1] - view.y) * view.scale })).filter((s) => s.x > -20 && s.y > -20 && s.x < size.w + 20 && s.y < size.h + 20);
  }, [stations, view, size, atlas]);
  const labels = useMemo(() => {
    const wanted = journey ? journey.legs.flatMap((l) => (l.mode === "RIDE" ? [l.from, l.to] : [])).map((p) => ({ name: p.name, at: project(p.lat, p.lon) })).map((p) => ({ name: p.name, x: (p.at[0] - view!.x) * view!.scale, y: (p.at[1] - view!.y) * view!.scale })) : visible.slice(0, 400).map((s) => ({ name: s.station.name, x: s.x, y: s.y }));
    return place(wanted.map((s): Box & typeof s & { flip: boolean } => {
      const long = s.name.length * 7.2;
      // Près du bord droit, le nom passe à gauche de l'arrêt.
      const flip = s.x + 13 + long > size!.w;
      return { ...s, flip, left: flip ? s.x - 13 - long : s.x + 7, right: flip ? s.x - 7 : s.x + 13 + long, top: s.y - 9, bottom: s.y + 9 };
    }));
  }, [visible, journey, view, size]);
  const screen = (p: { lat: number; lon: number }): [number, number] => { const [x, y] = project(p.lat, p.lon); return [(x - view!.x) * view!.scale, (y - view!.y) * view!.scale]; };
  const color = (id: string | null) => `#${atlas.lines.find((l) => l.id === id)?.color ?? "333333"}`;

  return (
    <div className="map" ref={holder}>
      {view && size && (
        <svg width={size.w} height={size.h} aria-hidden="true" onPointerDown={down} onPointerMove={move} onPointerUp={up} onPointerCancel={up}>
          <g transform={`scale(${view.scale}) translate(${-view.x} ${-view.y})`} opacity={journey ? 0.22 : 1}>
            {drawn.map(({ line, d }) => <path key={line.id} d={d} className={RAIL.has(line.mode) ? "rail" : "road"} stroke={`#${line.color}`} />)}
          </g>
          {!journey && visible.map((s) => <circle key={s.station.id} className="stop" cx={s.x} cy={s.y} r={s.rail ? 4.5 : 3} />)}
          {journey?.legs.map((l, i) => l.mode === "WALK" ? <path key={i} className="walk" d={path([screen(l.from), screen(l.to)])} /> : (
            <g key={i}><path className="taken" stroke={color(l.line)} d={path(l.calls.map(screen))} />{l.calls.map((c, j) => { const [x, y] = screen(c); const end = j === 0 || j === l.calls.length - 1; return <circle key={j} className="stop" cx={x} cy={y} r={end ? 6 : 3} />; })}</g>
          ))}
          {ends.map((p, i) => { const [x, y] = screen(p); return <g key={i} transform={`translate(${x} ${y})`}><path className={i === 0 ? "pin from" : "pin to"} d="M0 0C-3 -8 -10 -11 -10 -19A10 10 0 0 1 10 -19C10 -11 3 -8 0 0Z" /><circle cy={-19} r={3.5} className="hole" /></g>; })}
          {labels.map((l) => <text key={`${l.name}${l.x}`} x={l.flip ? l.x - 9 : l.x + 9} y={l.y + 4.5} textAnchor={l.flip ? "end" : undefined}>{l.name}</text>)}
        </svg>
      )}
      <div className="zoom"><button aria-label="Agrandir la carte" onClick={() => turn(1.6, size!.w / 2, size!.h / 2)}>+</button><button aria-label="Réduire la carte" onClick={() => turn(1 / 1.6, size!.w / 2, size!.h / 2)}>−</button></div>
      {menu && size && (
        <div className="menu" style={{ left: Math.min(Math.max(8, menu.x), size.w - 216), top: Math.min(menu.y + 10, size.h - 170) }}>
          <p className="strong">{menu.name}</p>
          <button onClick={() => { pick("from", menu.place); setMenu(undefined); }}>Partir d'ici</button>
          <button onClick={() => { pick("to", menu.place); setMenu(undefined); }}>Aller ici</button>
          {menu.station && <a href={`/arret${query({ id: menu.station.id })}`}>Prochains départs</a>}
        </div>
      )}
    </div>
  );
}
