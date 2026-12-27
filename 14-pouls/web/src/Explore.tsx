import { useMemo, useRef, useState } from "react";
import { format, legend } from "./format";
import { call, ErrorText, go, query, useAction, useData, useTitle } from "./lib";
import { type Dashboard, fill, stepFor } from "./metrics";
import { PanelView } from "./PanelView";
import { RangeBar, useParams, useRange } from "./RangeBar";

const FUNCTIONS = ["rate", "increase", "sum by", "avg by", "max by", "count by", "topk", "histogram_quantile", "avg_over_time", "max_over_time", "quantile_over_time", "predict_linear", "absent", "label_replace", "clamp_min", "offset"];
type Metadata = Record<string, { type: string; help: string }[]>;
const TYPES: Record<string, string> = { counter: "compteur", gauge: "jauge", histogram: "histogramme", summary: "résumé" };

/** Un compteur ne fait que monter : c'est sa vitesse qui parle. Un histogramme se lit par ses quantiles. */
export function suggestion(metric: string, meta: Metadata): string {
  if (metric.endsWith("_bucket")) return `histogram_quantile(0.95, sum by (le) (rate(${metric}[$interval])))`;
  return meta[metric]?.[0]?.type === "counter" || /_(total|sum|count)$/.test(metric) ? `rate(${metric}[$interval])` : metric;
}

/** Ce qu'on peut proposer pour le mot en cours de frappe. */
export function complete(text: string, caret: number, names: string[]): { start: number; options: string[] } {
  const word = /[a-zA-Z_:][\w:]*$/.exec(text.slice(0, caret))?.[0] ?? "", start = caret - word.length;
  if (word.length < 2 || (text.slice(0, start).split('"').length - 1) % 2) return { start, options: [] };
  const all = [...FUNCTIONS, ...names].filter((n) => n !== word && n.toLowerCase().includes(word.toLowerCase()));
  return { start, options: all.sort((a, b) => Number(b.startsWith(word)) - Number(a.startsWith(word))).slice(0, 8) };
}

export function ExplorePage() {
  const { params, set } = useParams();
  const asked = params.get("requete") ?? "";
  const [text, setText] = useState(asked);
  const [caret, setCaret] = useState(0);
  const [search, setSearch] = useState("");
  const area = useRef<HTMLTextAreaElement>(null);
  const control = useRange("1h");
  const names = useData<{ data: string[] }>("/v1/label/__name__/values"), metadata = useData<{ data: Metadata }>("/v1/metadata"), boards = useData<{ id: string; name: string }[]>("/dashboards");
  const { busy, error, run } = useAction();
  useTitle("Explorer");
  const metas = metadata.data?.data ?? {}, all = names.data?.data ?? [];
  const help = (n: string) => metas[n]?.[0] ?? metas[n.replace(/_(bucket|sum|count)$/, "")]?.[0];
  const hints = useMemo(() => complete(text, caret, all), [text, caret, all]);
  const accept = (option: string) => { const next = text.slice(0, hints.start) + option + text.slice(caret); setText(next); setCaret(0); requestAnimationFrame(() => { area.current?.focus(); area.current?.setSelectionRange(hints.start + option.length, hints.start + option.length); }); };
  const submit = (q = text) => { setText(q); setCaret(0); set({ requete: q || null }); };
  const found = all.filter((n) => `${n} ${help(n)?.help ?? ""}`.toLowerCase().includes(search.toLowerCase()));
  const panel = { id: "x", title: "Résultat", look: "LINES" as const, queries: [{ expr: asked, legend: "" }], unit: "", width: 3, limit: null };
  return (
    <main id="contenu" tabIndex={-1} className="explore">
      <div className="main">
        <h1>Explorer</h1>
        <form className="ask" onSubmit={(e) => { e.preventDefault(); submit(); }}>
          <label>Requête<textarea ref={area} rows={3} spellCheck={false} autoCapitalize="off" value={text} aria-describedby="aide" onChange={(e) => { setText(e.target.value); setCaret(e.target.selectionStart); }}
            onKeyDown={(e) => { if (e.key === "Enter" && !e.shiftKey) { e.preventDefault(); submit(); } else if (e.key === "Tab" && !e.shiftKey && hints.options[0]) { e.preventDefault(); accept(hints.options[0]); } else if (e.key === "Escape") setCaret(0); }} /></label>
          {hints.options.length > 0 && <ul className="hints" aria-label="Propositions">{hints.options.map((o) => <li key={o}><button type="button" onClick={() => accept(o)}>{o}</button></li>)}</ul>}
          <div className="row"><button className="primary">Afficher</button><p id="aide" className="muted">Entrée pour afficher, Maj + Entrée pour aller à la ligne, Tab pour compléter.</p></div>
        </form>
        <RangeBar control={control} />
        {asked ? <><section className="panel" aria-label="Résultat"><PanelView key={asked} panel={panel} range={control.range} choices={{}} onZoom={control.zoom} /></section>
          <Now expr={fill(asked, stepFor(control.range.to - control.range.from), {})} at={control.range.to} />
          <div className="inline"><label>Ajouter ce graphique au tableau<select id="tableau" defaultValue="">{(boards.data ?? []).map((b) => <option key={b.id} value={b.id}>{b.name}</option>)}</select></label>
            <button disabled={busy || !boards.data?.length} onClick={() => { const id = (document.getElementById("tableau") as HTMLSelectElement).value; void run(async () => { const d = await call<Dashboard>("GET", `/dashboards/${id}`); await call("PUT", `/dashboards/${id}`, { ...d, panels: [...d.panels, { ...panel, id: "", title: asked.slice(0, 120), width: 2 }] }); go(`/tableaux/${id}`); }); }}>Ajouter</button>
            <a className="button" href={`/alertes${query({ requete: fill(asked, 60, {}) })}`}>En faire une alerte</a></div><ErrorText error={error} /></>
          : <p>Choisissez une mesure dans la liste, ou écrivez une requête PromQL, le langage de Prometheus.</p>}
      </div>
      <aside aria-label="Mesures"><label>Chercher une mesure<input type="search" value={search} onChange={(e) => setSearch(e.target.value)} /></label><ErrorText error={names.error} />
        <ul>{found.slice(0, 200).map((n) => <li key={n}><button className="plain" onClick={() => submit(suggestion(n, metas))}><span>{n}</span>{help(n) && <small>{[TYPES[help(n)!.type], help(n)!.help].filter(Boolean).join(" : ")}</small>}</button></li>)}</ul>{found.length > 200 && <p className="muted">et {found.length - 200} autres</p>}{names.data && found.length === 0 && <p>{all.length ? "Aucune mesure de ce nom." : "Aucune mesure reçue. Ajoutez une source."}</p>}</aside>
    </main>
  );
}

/** Les valeurs au dernier instant, avec toutes leurs étiquettes. */
function Now({ expr, at }: { expr: string; at: number }) {
  const r = useData<{ data: { resultType: string; result: { metric: Record<string, string>; value: [number, string] }[] } }>(`/v1/query${query({ query: expr, time: Math.floor(at / 1000) })}`);
  if (r.data?.data.resultType !== "vector") return null;
  const rows = r.data.data.result;
  return <details><summary>Dernières valeurs ({rows.length})</summary><div className="scroll"><table className="values"><thead><tr><th scope="col">Série</th><th scope="col">Valeur</th></tr></thead><tbody>{rows.slice(0, 500).map((s) => <tr key={JSON.stringify(s.metric)}><th scope="row">{legend("", s.metric)}</th><td>{format(Number(s.value[1].replace("Inf", "Infinity")), "")}</td></tr>)}</tbody></table></div></details>;
}
