import { useEffect, useRef, useState } from "react";
import { Bars, Chart, type Line, Stat } from "./Chart";
import { type Labels, legend } from "./format";
import { ErrorText } from "./lib";
import { fill, instant, type Panel, range, type Series, stepFor } from "./metrics";

/** Une couleur suit sa série tant que la page est ouverte : cacher ou perdre une série ne repeint pas les autres. */
function useSlots() {
  const slots = useRef(new Map<string, number>());
  return (name: string) => { let s = slots.current.get(name); if (s === undefined) slots.current.set(name, (s = slots.current.size)); return s; };
}

export function toLines(results: { series: Series[]; legend: string }[], slot: (name: string) => number): Line[] {
  const names = new Set<string>();
  return results.flatMap(({ series, legend: template }) => series.map((s) => {
    let name = legend(template, s.labels);
    if (names.has(name)) name = `${name} (${legend("", s.labels as Labels)})`;
    names.add(name);
    return { name, points: s.points, slot: slot(name) };
  }));
}

export interface Range { from: number; to: number }

export function PanelView({ panel, range: { from, to }, choices, onZoom }: { panel: Panel; range: Range; choices: Record<string, string[]>; onZoom?: (from: number, to: number) => void }) {
  const [state, setState] = useState<{ lines: Line[]; from: number; to: number; step: number; key: string }>();
  const [error, setError] = useState<unknown>();
  const [busy, setBusy] = useState(true);
  const slot = useSlots();
  const step = stepFor(to - from, panel.look === "STAT" ? 60 : panel.width === 1 ? 160 : 300), key = JSON.stringify([panel.queries, panel.look, choices, step]);
  // Des instants ronds : les mêmes points reviennent d'un rafraîchissement à l'autre, la courbe ne tremble pas.
  const end = Math.floor(to / 1000 / step) * step * 1000, start = Math.ceil(from / 1000 / step) * step * 1000;
  useEffect(() => {
    const abort = new AbortController();
    setBusy(true);
    Promise.all(panel.queries.map(async (q) => { const expr = fill(q.expr, step, choices); return { legend: q.legend, series: await (panel.look === "BARS" ? instant(expr, to, abort.signal) : range(expr, start, end, step, abort.signal)) }; }))
      .then((r) => { setState({ lines: toLines(r, slot), from: start, to: end, step, key }); setError(undefined); setBusy(false); })
      .catch((e) => { if (!abort.signal.aborted) { setError(e); setBusy(false); } });
    return () => abort.abort();
  }, [key, start, end]); // eslint-disable-line react-hooks/exhaustive-deps
  if (error) return <ErrorText error={error} />;
  if (!state) return <p className="muted wait" role="status">Chargement…</p>;
  const { lines } = state, empty = lines.every((l) => l.points.length === 0);
  return (
    <div className={busy && state.key !== key ? "stale" : undefined}>
      {empty ? <p className="muted wait">Aucune mesure sur cette période.</p>
        : panel.look === "BARS" ? <Bars lines={lines} unit={panel.unit} limit={panel.limit} />
        : panel.look === "STAT" ? lines.slice(0, 4).map((l) => <div key={l.name}>{lines.length > 1 && <p className="muted">{l.name}</p>}<Stat line={l} unit={panel.unit} limit={panel.limit} from={state.from} to={state.to} /></div>)
        : <Chart title={panel.title} lines={lines} from={state.from} to={state.to} step={state.step} unit={panel.unit} stacked={panel.look === "STACK"} limit={panel.limit} onZoom={onZoom} />}
    </div>
  );
}
