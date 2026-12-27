import { type FormEvent, useEffect, useRef, useState } from "react";
import { UNITS } from "./format";
import { call, ErrorText, go, Loaded, plural, useAction, useData, useTitle } from "./lib";
import { type Dashboard, labelValues, type Panel, type Variable } from "./metrics";
import { PanelView, type Range } from "./PanelView";
import { RangeBar, useParams, useRange } from "./RangeBar";

export function DashboardsPage() {
  const list = useData<{ id: string; name: string; panels: number }[]>("/dashboards");
  const { busy, error, run } = useAction();
  useTitle("Tableaux");
  return (
    <main id="contenu" tabIndex={-1} className="page">
      <h1>Tableaux</h1>
      <Loaded from={list}>{(all) => all.length === 0 ? <p>Aucun tableau pour l'instant. Créez le premier ci-dessous.</p> : <ul className="rows">{all.map((d) => <li key={d.id}><a className="strong" href={`/tableaux/${d.id}`}>{d.name}</a><span className="muted">{plural(d.panels, "graphique")}</span></li>)}</ul>}</Loaded>
      <form className="inline" onSubmit={(e) => { e.preventDefault(); const name = new FormData(e.currentTarget).get("name"); void run(async () => { const d = await call<Dashboard>("POST", "/dashboards", { name, panels: [], variables: [] }); go(`/tableaux/${d.id}?modifier=1`); }); }}>
        <label>Nouveau tableau<input name="name" required maxLength={80} /></label><button disabled={busy}>Créer</button></form>
      <ErrorText error={error} />
    </main>
  );
}

function useChoices(variables: Variable[]) {
  const { params, set } = useParams();
  const [options, setOptions] = useState<Record<string, string[]>>({});
  const key = JSON.stringify(variables);
  useEffect(() => { let on = true; for (const v of variables) labelValues(v.label, v.metric).then((values) => { if (on) setOptions((o) => ({ ...o, [v.name]: values })); }).catch(() => {}); return () => { on = false; }; }, [key]); // eslint-disable-line react-hooks/exhaustive-deps
  const choices = Object.fromEntries(variables.map((v) => [v.name, params.getAll(`v-${v.name}`)]));
  return { choices, fields: variables.map((v) => <label key={v.name}>{v.name[0]!.toUpperCase() + v.name.slice(1)}<select value={choices[v.name]![0] ?? ""} onChange={(e) => set({ [`v-${v.name}`]: e.target.value || null }, true)}><option value="">Toutes les valeurs</option>{[...new Set([...(options[v.name] ?? []), ...choices[v.name]!])].map((o) => <option key={o}>{o}</option>)}</select></label>) };
}

export function DashboardPage({ id }: { id: string }) {
  const saved = useData<Dashboard>(`/dashboards/${encodeURIComponent(id)}`);
  return saved.data ? <Board key={`${id}-${saved.data.version}`} saved={saved.data} reload={saved.reload} /> : <main id="contenu" tabIndex={-1} className="page">{saved.error ? <ErrorText error={saved.error} /> : <p role="status">Chargement…</p>}</main>;
}

function Board({ saved, reload }: { saved: Dashboard; reload: () => Promise<void> }) {
  const { params, set } = useParams();
  const editing = params.has("modifier");
  const [draft, setDraft] = useState(saved);
  const [open, setOpen] = useState<Panel>();
  const control = useRange();
  const board = editing ? draft : saved;
  const { choices, fields } = useChoices(board.variables);
  const { busy, error, run } = useAction();
  const changed = JSON.stringify(draft) !== JSON.stringify(saved);
  useTitle(saved.name);
  useEffect(() => {
    if (!changed) return;
    const warn = (e: BeforeUnloadEvent) => e.preventDefault();
    addEventListener("beforeunload", warn);
    return () => removeEventListener("beforeunload", warn);
  }, [changed]);
  const change = (panels: Panel[]) => setDraft({ ...draft, panels });
  const move = (i: number, by: number) => { const p = [...draft.panels], [one] = p.splice(i, 1); p.splice(i + by, 0, one!); change(p); };
  return (
    <main id="contenu" tabIndex={-1} className="board">
      <div className="top">
        <h1>{editing ? <input aria-label="Nom du tableau" value={draft.name} maxLength={80} onChange={(e) => setDraft({ ...draft, name: e.target.value })} /> : saved.name}</h1>
        {editing ? <div className="row"><button className="primary" disabled={busy || !changed} onClick={() => void run(async () => { await call("PUT", `/dashboards/${saved.id}`, draft); set({ modifier: null }, true); await reload(); })}>Enregistrer</button>
          <button disabled={busy} onClick={() => { if (!changed || confirm("Abandonner les changements ?")) { setDraft(saved); set({ modifier: null }, true); } }}>Annuler</button>
          <button className="quiet" disabled={busy} onClick={() => { if (confirm(`Supprimer le tableau ${saved.name} ?`)) void run(async () => { await call("DELETE", `/dashboards/${saved.id}`); go("/tableaux"); }); }}>Supprimer le tableau</button></div>
          : <button onClick={() => set({ modifier: "1" }, true)}>Modifier</button>}
      </div>
      <ErrorText error={error} />
      <RangeBar control={control}>{fields}</RangeBar>
      {board.panels.length === 0 && !editing && <p>Ce tableau est vide.</p>}
      <div className="panels">{board.panels.map((p, i) => (
        <section key={p.id} className={`panel w${p.width}`} aria-label={p.title}><div className="head"><h2>{p.title}</h2>{editing && <div className="tools"><button aria-label={`Avancer ${p.title}`} disabled={i === 0} onClick={() => move(i, -1)}>←</button><button aria-label={`Reculer ${p.title}`} disabled={i === board.panels.length - 1} onClick={() => move(i, 1)}>→</button><button aria-label={`Modifier ${p.title}`} onClick={() => setOpen(p)}>Modifier</button><button aria-label={`Retirer ${p.title}`} onClick={() => change(draft.panels.filter((o) => o !== p))}>Retirer</button></div>}</div>
          <PanelView panel={p} range={control.range} choices={choices} onZoom={control.zoom} /></section>))}
        {editing && <button className="panel add" onClick={() => setOpen({ id: crypto.randomUUID().slice(0, 8), title: "", look: "LINES", queries: [{ expr: "", legend: "" }], unit: "", width: 1, limit: null })}>Ajouter un graphique</button>}</div>
      {editing && <Variables variables={draft.variables} change={(variables) => setDraft({ ...draft, variables })} />}
      {open && <PanelEditor panel={open} range={control.range} choices={choices} close={() => setOpen(undefined)} save={(p) => { change(draft.panels.some((o) => o.id === p.id) ? draft.panels.map((o) => (o.id === p.id ? p : o)) : [...draft.panels, p]); setOpen(undefined); }} />}
    </main>
  );
}

function Variables({ variables, change }: { variables: Variable[]; change: (v: Variable[]) => void }) {
  const add = (e: FormEvent<HTMLFormElement>) => { e.preventDefault(); const f = new FormData(e.currentTarget); change([...variables, { name: String(f.get("name")), label: String(f.get("label")), metric: String(f.get("metric")) || null }]); e.currentTarget.reset(); };
  return (
    <section className="page"><h2>Listes de choix</h2><p>Une liste apparaît en haut du tableau. Dans les requêtes, elle s'utilise ainsi : <code>{'instance=~"$machine"'}</code></p>
      {variables.length > 0 && <ul className="rows">{variables.map((v) => <li key={v.name}><span><code>${v.name}</code> : valeurs de l'étiquette {v.label}</span><button aria-label={`Retirer ${v.name}`} onClick={() => change(variables.filter((o) => o !== v))}>Retirer</button></li>)}</ul>}
      <form className="inline" onSubmit={add}><label>Nom<input name="name" required pattern="[a-z][a-z0-9_]*" maxLength={30} placeholder="machine" /></label><label>Étiquette<input name="label" required pattern="[a-zA-Z_][a-zA-Z0-9_]*" placeholder="instance" /></label><label>Dans la mesure (facultatif)<input name="metric" placeholder="up" /></label><button>Ajouter la liste</button></form></section>
  );
}

const LOOKS: Record<Panel["look"], string> = { LINES: "Courbes", STACK: "Courbes empilées", STAT: "Un chiffre", BARS: "Barres, dernière valeur" };

export function PanelEditor({ panel, range, choices, save, close }: { panel: Panel; range: Range; choices: Record<string, string[]>; save: (p: Panel) => void; close: () => void }) {
  const [p, setP] = useState(panel);
  const [shown, setShown] = useState(panel);
  const dialog = useRef<HTMLDialogElement>(null);
  useEffect(() => { dialog.current?.showModal(); }, []);
  // L'aperçu attend une pause dans la frappe.
  useEffect(() => { const t = setTimeout(() => setShown(p), 500); return () => clearTimeout(t); }, [p]);
  const query = (i: number, change: Partial<Panel["queries"][number]>) => setP({ ...p, queries: p.queries.map((q, k) => (k === i ? { ...q, ...change } : q)) });
  const ready = shown.queries.every((q) => q.expr.trim());
  return (
    <dialog ref={dialog} className="editor" aria-label="Graphique" onClose={close}>
      <form onSubmit={(e) => { e.preventDefault(); save(p); }}>
        <div className="fields"><label className="grow">Titre<input required maxLength={120} value={p.title} onChange={(e) => setP({ ...p, title: e.target.value })} /></label>
          <label>Présentation<select value={p.look} onChange={(e) => setP({ ...p, look: e.target.value as Panel["look"] })}>{Object.entries(LOOKS).map(([k, t]) => <option key={k} value={k}>{t}</option>)}</select></label>
          <label>Unité<select value={p.unit} onChange={(e) => setP({ ...p, unit: e.target.value })}>{Object.entries(UNITS).map(([k, t]) => <option key={k} value={k}>{t}</option>)}</select></label>
          <label>Largeur<select value={p.width} onChange={(e) => setP({ ...p, width: Number(e.target.value) })}><option value={1}>Un tiers</option><option value={2}>Deux tiers</option><option value={3}>Toute la ligne</option></select></label>
          <label>Seuil (facultatif)<input type="number" step="any" value={p.limit ?? ""} onChange={(e) => setP({ ...p, limit: e.target.value === "" ? null : Number(e.target.value) })} /></label></div>
        {p.queries.map((q, i) => <div className="fields" key={i}><label className="grow">Requête{p.queries.length > 1 && ` ${i + 1}`}<textarea required rows={2} spellCheck={false} value={q.expr} onChange={(e) => query(i, { expr: e.target.value })} /></label><label>Légende<input value={q.legend} maxLength={200} placeholder="{instance}" onChange={(e) => query(i, { legend: e.target.value })} /></label>{p.queries.length > 1 && <button type="button" onClick={() => setP({ ...p, queries: p.queries.filter((_, k) => k !== i) })}>Retirer</button>}</div>)}
        <p><button type="button" className="link" disabled={p.queries.length >= 8} onClick={() => setP({ ...p, queries: [...p.queries, { expr: "", legend: "" }] })}>Ajouter une requête</button></p>
        <div className="preview" aria-label="Aperçu">{ready ? <PanelView panel={shown} range={range} choices={choices} /> : <p className="muted wait">L'aperçu apparaîtra ici.</p>}</div>
        <div className="row"><button className="primary">Garder ce graphique</button><button type="button" onClick={() => dialog.current?.close()}>Annuler</button></div>
      </form>
    </dialog>
  );
}
