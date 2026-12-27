import type { PlanContent, Solution } from "./api";
import { duration, kilometers, letter, secondsToTime } from "./format";

/** Une ligne par tournée : trajets en trait fin, livraisons en blocs, à l'échelle du temps. */
export function Timeline({ content, solution, focus, onFocus, selected, onSelect }: {
  content: PlanContent; solution: Solution; focus: number | null; onFocus: (vehicle: number | null) => void; selected: number | null; onSelect: (stop: number) => void;
}) {
  const used = solution.routes.filter((r) => content.vehicles[r.vehicle]);
  if (used.length === 0) return null;
  const from = Math.floor(Math.min(...used.map((r) => r.departure)) / 3600) * 3600;
  const to = Math.ceil(Math.max(...used.map((r) => r.arrival)) / 3600) * 3600;
  const at = (seconds: number) => `${((seconds - from) / (to - from)) * 100}%`;
  const step = to - from > 8 * 3600 ? 2 * 3600 : 3600;
  const hours = Array.from({ length: Math.floor((to - from) / step) + 1 }, (_, i) => from + i * step);
  return (
    <section className="timeline" aria-label="Horaires des tournées">
      <div className="track hours" aria-hidden="true">{hours.map((h) => <span key={h} style={{ left: at(h) }}>{secondsToTime(h)}</span>)}</div>
      {used.map((r) => {
        const vehicle = content.vehicles[r.vehicle]!;
        return (
          <div className="line" key={r.vehicle} style={{ "--color": `var(--v${r.vehicle})`, opacity: focus === null || focus === r.vehicle ? 1 : 0.4 } as React.CSSProperties}>
            <button className="vehicle" aria-pressed={focus === r.vehicle} onClick={() => onFocus(focus === r.vehicle ? null : r.vehicle)}>
              <b>{letter(r.vehicle)}</b>
              <span>{vehicle.name}<small>{kilometers(r.meters)}, {duration(r.arrival - r.departure)}, {r.load}/{vehicle.capacity}</small></span>
            </button>
            <div className="track">
              <i className="drive" style={{ left: at(r.departure), right: `calc(100% - ${at(r.arrival)})` }} />
              {r.visits.map((v) => {
                const title = `${content.stops[v.stop]?.name ?? ""}, ${secondsToTime(v.begin)} à ${secondsToTime(v.departure)}`;
                return <button key={v.stop} className="visit" title={title} aria-label={title} aria-pressed={selected === v.stop} style={{ left: at(v.begin), width: `calc(${at(v.departure)} - ${at(v.begin)})` }} onClick={() => onSelect(v.stop)} />;
              })}
            </div>
          </div>
        );
      })}
    </section>
  );
}
