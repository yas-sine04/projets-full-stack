import { type ReactNode, useEffect, useState } from "react";
import { go, query, useLocation } from "./lib";
import { type Range } from "./PanelView";

const PRESETS: [string, string, number][] = [["15m", "15 minutes", 0.25], ["1h", "1 heure", 1], ["6h", "6 heures", 6], ["1j", "1 jour", 24], ["2j", "2 jours", 48], ["7j", "7 jours", 168], ["30j", "30 jours", 720]];
const HOUR = 3_600_000, REFRESH = 15_000;
const local = (t: number) => new Date(t - new Date(t).getTimezoneOffset() * 60_000).toISOString().slice(0, 16);

/** Change des paramètres de l'adresse, en gardant les autres. */
export function useParams() {
  const url = useLocation();
  const set = (values: Record<string, string | string[] | null>, replace = false) => {
    const next: Record<string, string | string[] | null> = {};
    for (const k of new Set(url.searchParams.keys())) next[k] = url.searchParams.getAll(k);
    go(url.pathname + query({ ...next, ...values }), replace);
  };
  return { params: url.searchParams, set };
}

/** La période affichée est dans l'adresse : un lien partagé montre la même chose. */
export function useRange(fallback = "6h") {
  const { params, set } = useParams();
  const from = Number(params.get("de")), to = Number(params.get("a")), fixed = from > 0 && to > from, preset = PRESETS.find(([k]) => k === params.get("plage")) ?? PRESETS.find(([k]) => k === fallback)!;
  const [now, setNow] = useState(Date.now);
  useEffect(() => {
    if (fixed) return;
    setNow(Date.now());
    const timer = setInterval(() => { if (!document.hidden) setNow(Date.now()); }, REFRESH);
    return () => clearInterval(timer);
  }, [fixed, preset]);
  const range: Range = fixed ? { from, to } : { from: now - preset[2] * HOUR, to: now };
  return { range, fixed, preset: preset[0], zoom: (a: number, b: number) => set({ de: String(a), a: String(Math.max(b, a + 60_000)), plage: null }), choose: (key: string) => set({ plage: key, de: null, a: null }) };
}

export function RangeBar({ control: { range, fixed, preset, zoom, choose }, children }: { control: ReturnType<typeof useRange>; children?: ReactNode }) {
  return (
    <div className="filters">
      <label>Période<select value={fixed ? "fixe" : preset} onChange={(e) => (e.target.value === "fixe" ? zoom(Math.round(range.from), Math.round(range.to)) : choose(e.target.value))}>{PRESETS.map(([k, text]) => <option key={k} value={k}>{text}, en direct</option>)}<option value="fixe">Dates précises</option></select></label>
      {fixed && <><label>Du<input type="datetime-local" value={local(range.from)} onChange={(e) => { const t = Date.parse(e.target.value); if (t) zoom(t, Math.max(range.to, t + 60_000)); }} /></label><label>Au<input type="datetime-local" value={local(range.to)} onChange={(e) => { const t = Date.parse(e.target.value); if (t > range.from) zoom(range.from, t); }} /></label></>}
      {children}
    </div>
  );
}
