import { type MouseEvent, useLayoutEffect, useMemo, useRef, useState } from "react";
import type { Place, PlanContent, Solution } from "./api";
import { formatNumber, letter } from "./format";
import { fit, scaleBar } from "./projection";

interface Props {
  content: PlanContent;
  solution: Solution | null;
  selected: number | null;
  onSelect: (stop: number) => void;
  /** Véhicule mis en avant ; les autres sont estompés. */
  focus: number | null;
  /** Appelé au clic quand on place un point ; nul sinon. */
  onPlace: ((place: Place) => void) | null;
}

export function MapView({ content, solution, selected, onSelect, focus, onPlace }: Props) {
  const box = useRef<HTMLDivElement>(null);
  const [size, setSize] = useState({ width: 0, height: 0 });
  useLayoutEffect(() => {
    const element = box.current!;
    const measure = () => setSize({ width: element.clientWidth, height: element.clientHeight });
    measure();
    const observer = new ResizeObserver(measure);
    observer.observe(element);
    return () => observer.disconnect();
  }, []);

  const { depot, stops, vehicles } = content;
  const map = useMemo(() => fit([depot, ...stops.map((s) => s.at)], size.width, size.height, 36), [depot, stops, size]);
  /** Étiquette de chaque livraison planifiée : lettre du véhicule et rang dans la tournée. */
  const labels = useMemo(() => {
    const out = new Map<number, { vehicle: number; text: string }>();
    for (const r of solution?.routes ?? []) r.visits.forEach((v, i) => out.set(v.stop, { vehicle: r.vehicle, text: `${letter(r.vehicle)}${i + 1}` }));
    return out;
  }, [solution]);

  if (size.width === 0) return <div className="map" ref={box} />;
  const bar = scaleBar(map.pixelsPerKm, 120);
  const home = map.toScreen(depot);
  const click = (e: MouseEvent<SVGSVGElement>) => {
    if (!onPlace) return;
    const rect = e.currentTarget.getBoundingClientRect();
    const p = map.toPlace(e.clientX - rect.left, e.clientY - rect.top);
    onPlace({ lat: Math.round(p.lat * 1e5) / 1e5, lon: Math.round(p.lon * 1e5) / 1e5 });
  };
  return (
    <div className={onPlace ? "map placing" : "map"} ref={box}>
      <svg width={size.width} height={size.height} role="group" aria-label="Carte des livraisons" onClickCapture={onPlace ? (e) => { e.stopPropagation(); click(e); } : undefined}>
        <defs>
          <pattern id="grid" width={bar.pixels} height={bar.pixels} patternUnits="userSpaceOnUse"><path d={`M${bar.pixels} 0H0V${bar.pixels}`} fill="none" className="grid" /></pattern>
        </defs>
        <rect width="100%" height="100%" fill="url(#grid)" />
        {solution?.routes.map((r) => (
          <polyline key={r.vehicle} className="route" stroke={`var(--v${r.vehicle})`} opacity={focus === null || focus === r.vehicle ? 1 : 0.15}
            points={[home, ...r.visits.flatMap((v) => stops[v.stop] ? [map.toScreen(stops[v.stop]!.at)] : []), home].map((p) => `${p.x},${p.y}`).join(" ")} />
        ))}
        {stops.map((s, i) => {
          const { x, y } = map.toScreen(s.at);
          const label = labels.get(i);
          const missing = solution !== null && !label;
          const title = `${s.name}${label ? `, ${vehicles[label.vehicle]?.name ?? ""}, étape ${label.text}` : missing ? ", non planifiée" : ""}`;
          return (
            <g key={i} transform={`translate(${x} ${y})`} role="button" tabIndex={0} aria-label={title} aria-pressed={selected === i}
              className={`stop${selected === i ? " selected" : ""}${missing ? " missing" : ""}`}
              opacity={focus !== null && label?.vehicle !== focus && selected !== i ? 0.25 : 1}
              onClick={() => onSelect(i)}
              onKeyDown={(e) => {
                if (e.key !== "Enter" && e.key !== " ") return;
                e.preventDefault();
                onSelect(i);
              }}>
              <title>{title}</title>
              {label
                ? <><rect x={-15} y={-10} width={30} height={20} rx={10} style={{ stroke: `var(--v${label.vehicle})` }} /><text dy="0.35em">{label.text}</text></>
                : <><circle r={missing ? 9 : 7} />{missing && <text dy="0.35em">!</text>}</>}
            </g>
          );
        })}
        <g transform={`translate(${home.x} ${home.y})`} className="depot"><title>Dépôt</title><path d="M-13 13V-3L0-13 13-3V13Z" /><path d="M-5 13V3H5V13" className="door" /></g>
        <g transform={`translate(16 ${size.height - 16})`} className="scale"><path d={`M0-6V0H${bar.pixels}V-6`} /><text x={bar.pixels + 8}>{formatNumber(bar.km)} km</text></g>
      </svg>
      {onPlace && <p className="map-hint">Cliquez sur la carte pour choisir l'emplacement.</p>}
    </div>
  );
}
