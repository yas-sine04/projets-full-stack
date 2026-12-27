import { useEffect, useRef, useState } from "react";
import { format, legend, moment, since } from "./format";
import { call, ErrorText, Loaded, plural, query, useAction, useData, useLocation, useTitle } from "./lib";

type Severity = "CRITICAL" | "WARNING" | "INFO";
export const SEVERITY: Record<Severity, [string, string]> = { CRITICAL: ["Grave", "■"], WARNING: ["À surveiller", "▲"], INFO: ["Pour information", "●"] };
interface Rule { id: string; name: string; query: string; seconds: number; severity: Severity; message: string; mutedUntil: number }
interface Alert { labels: Record<string, string>; since: number; firing: boolean; value: number }
interface Incident { id: string; rule: string; name: string; severity: Severity; message: string; labels: Record<string, string>; start: number; end: number }
export interface AlertsData { rules: { rule: Rule; error: string | null; alerts: Alert[] }[]; incidents: Incident[]; waiting: number }

export const Badge = ({ severity }: { severity: Severity }) => <span className={`badge ${severity.toLowerCase()}`}><i aria-hidden="true">{SEVERITY[severity][1]}</i>{SEVERITY[severity][0]}</span>;

const EMPTY: Rule = { id: "", name: "", query: "", seconds: 60, severity: "WARNING", message: "", mutedUntil: 0 };

export function AlertsPage({ data, reload }: { data: { data?: AlertsData; error?: unknown }; reload: () => Promise<void> }) {
  const { searchParams } = useLocation();
  const [open, setOpen] = useState<Rule | undefined>(() => (searchParams.get("requete") ? { ...EMPTY, query: searchParams.get("requete")! } : undefined));
  const { busy, error, run } = useAction();
  useTitle("Alertes");
  const act = (action: () => Promise<unknown>) => void run(async () => { await action(); await reload(); });
  return (
    <main id="contenu" tabIndex={-1} className="page">
      <div className="top"><h1>Alertes</h1><button className="primary" onClick={() => setOpen(EMPTY)}>Nouvelle règle</button></div>
      <ErrorText error={error} />
      <Loaded from={data}>{({ rules, incidents, waiting }) => {
        const now = Date.now(), current = incidents.filter((i) => i.end === 0), past = incidents.filter((i) => i.end !== 0);
        return <>
          {current.length === 0 ? <p className="calm">Aucune alerte en cours.</p> : <ul className="current">{current.map((i) => <li key={i.id} className={i.severity.toLowerCase()}><Badge severity={i.severity} /><p className="strong">{i.message}</p><p className="muted">{i.name}, depuis {since(now - i.start)}</p></li>)}</ul>}
          {waiting > 0 && <p className="muted">{plural(waiting, "message")} en attente d'envoi.</p>}
          <h2>Règles</h2>
          {rules.length === 0 ? <p>Aucune règle pour l'instant.</p> : <ul className="rows">{rules.map(({ rule: r, error: broken, alerts }) => { const firing = alerts.filter((a) => a.firing).length, muted = r.mutedUntil > now; return (
            <li key={r.id}><div><p><span className="strong">{r.name}</span> <Badge severity={r.severity} /></p><p><a href={`/explorer${query({ requete: r.query })}`}><code>{r.query}</code></a></p>
              {broken ? <p className="error">Ne peut pas être évaluée : {broken}</p> : <p className="muted">{firing ? `${plural(firing, "alerte")} en cours` : alerts.length ? `Condition remplie depuis ${since(now - Math.min(...alerts.map((a) => a.since)))}, déclenchement après ${since(r.seconds * 1000)}` : "Rien à signaler"}{muted && `. En sourdine jusqu'au ${moment(r.mutedUntil)}`}</p>}</div>
              <div className="row"><button aria-label={`Modifier ${r.name}`} onClick={() => setOpen(r)}>Modifier</button>
                {muted ? <button disabled={busy} onClick={() => act(() => call("PUT", `/rules/${r.id}`, { ...r, mutedUntil: 0 }))}>Remettre le son</button>
                  : <select aria-label={`Sourdine pour ${r.name}`} value="" disabled={busy} onChange={(e) => act(() => call("PUT", `/rules/${r.id}`, { ...r, mutedUntil: now + Number(e.target.value) * 3_600_000 }))}><option value="" disabled>Sourdine</option><option value="1">1 heure</option><option value="8">8 heures</option><option value="24">1 jour</option><option value="168">1 semaine</option></select>}</div></li>); })}</ul>}
          <Hooks />
          <h2>Historique</h2>
          {past.length === 0 ? <p>Aucune alerte terminée.</p> : <ol className="history">{past.slice(0, 50).map((i) => <li key={i.id}><time dateTime={new Date(i.start).toISOString()}>{moment(i.start)}</time><Badge severity={i.severity} /><p>{i.message}<span className="muted">, pendant {since(i.end - i.start)}</span></p></li>)}</ol>}
        </>;
      }}</Loaded>
      {open && <RuleEditor rule={open} close={() => setOpen(undefined)} reload={reload} />}
    </main>
  );
}

const DURATIONS: [number, string][] = [[0, "Tout de suite"], [60, "1 minute"], [120, "2 minutes"], [300, "5 minutes"], [600, "10 minutes"], [1800, "30 minutes"], [3600, "1 heure"], [21_600, "6 heures"]];

function RuleEditor({ rule, close, reload }: { rule: Rule; close: () => void; reload: () => Promise<void> }) {
  const [r, setR] = useState(rule);
  const [asked, setAsked] = useState(rule.query);
  const dialog = useRef<HTMLDialogElement>(null);
  const { busy, error, run } = useAction();
  useEffect(() => { dialog.current?.showModal(); }, []);
  useEffect(() => { const t = setTimeout(() => setAsked(r.query), 500); return () => clearTimeout(t); }, [r.query]);
  const check = useData<{ data: { resultType: string; result: { metric: Record<string, string>; value: [number, string] }[] } }>(asked.trim() ? `/v1/query${query({ query: asked })}` : null);
  const matching = check.data?.data.resultType === "vector" ? check.data.data.result : [];
  const save = (action: () => Promise<unknown>) => void run(async () => { await action(); await reload(); dialog.current?.close(); });
  return (
    <dialog ref={dialog} className="editor" aria-label="Règle d'alerte" onClose={close}>
      <form className="stack" onSubmit={(e) => { e.preventDefault(); save(() => (r.id ? call("PUT", `/rules/${r.id}`, r) : call("POST", "/rules", r))); }}>
        <label>Nom<input required maxLength={120} value={r.name} onChange={(e) => setR({ ...r, name: e.target.value })} /></label>
        <label>Condition<textarea required rows={3} spellCheck={false} value={r.query} placeholder="machine_disque_libre_octets < 5e9" onChange={(e) => setR({ ...r, query: e.target.value })} /></label>
        {check.error ? <ErrorText error={check.error} /> : check.data && <p className="muted" role="status">{matching.length === 0 ? "En ce moment, aucune série ne remplit cette condition." : `En ce moment, ${plural(matching.length, "série")} : ${matching.slice(0, 3).map((m) => `${legend("", { ...m.metric, __name__: "" }) || "sans étiquette"} (${format(Number(m.value[1]), "")})`).join(", ")}${matching.length > 3 ? "…" : ""}`}</p>}
        <div className="fields"><label>Prévenir si cela dure depuis<select value={r.seconds} onChange={(e) => setR({ ...r, seconds: Number(e.target.value) })}>{(DURATIONS.some(([s]) => s === r.seconds) ? DURATIONS : [...DURATIONS, [r.seconds, since(r.seconds * 1000)] as [number, string]]).map(([s, t]) => <option key={s} value={s}>{t}</option>)}</select></label>
          <label>Gravité<select value={r.severity} onChange={(e) => setR({ ...r, severity: e.target.value as Severity })}>{Object.entries(SEVERITY).map(([k, [t]]) => <option key={k} value={k}>{t}</option>)}</select></label></div>
        <label>Message (facultatif)<input maxLength={500} value={r.message} placeholder="Il reste {value} octets sur {instance}" onChange={(e) => setR({ ...r, message: e.target.value })} /></label>
        <ErrorText error={error} />
        <div className="row"><button className="primary" disabled={busy}>Enregistrer la règle</button><button type="button" onClick={() => dialog.current?.close()}>Annuler</button>{r.id && <button type="button" className="quiet" disabled={busy} onClick={() => { if (confirm(`Supprimer la règle ${rule.name} ?`)) save(() => call("DELETE", `/rules/${r.id}`)); }}>Supprimer</button>}</div>
      </form>
    </dialog>
  );
}

interface Hook { id: string; name: string; url: string; signed: boolean; last: string | null; waiting: number }
function Hooks() {
  const list = useData<Hook[]>("/hooks");
  const { busy, error, run } = useAction();
  const [sent, setSent] = useState<string>();
  return (
    <>
      <h2>Qui prévenir</h2><p>Chaque alerte est envoyée à ces adresses, au format JSON. Le champ « text » est celui que lisent Slack et Mattermost.</p>
      <Loaded from={list}>{(all) => all.length > 0 && <ul className="rows">{all.map((h) => <li key={h.id}><div><p className="strong">{h.name}</p><p className="muted">{h.url}{h.signed && ", signé"}</p>{h.last && <p className="error">Dernier envoi raté : {h.last}</p>}{sent === h.id && <p role="status">Message d'essai arrivé.</p>}</div>
        <div className="row"><button disabled={busy} aria-label={`Essayer ${h.name}`} onClick={() => { setSent(undefined); void run(async () => { await call("POST", `/hooks/${h.id}/test`); setSent(h.id); }); }}>Essayer</button><button disabled={busy} aria-label={`Retirer ${h.name}`} onClick={() => { if (confirm(`Ne plus prévenir ${h.name} ?`)) void run(async () => { await call("DELETE", `/hooks/${h.id}`); await list.reload(); }); }}>Retirer</button></div></li>)}</ul>}</Loaded>
      <form className="inline" onSubmit={(e) => { e.preventDefault(); const form = e.currentTarget; void run(async () => { await call("POST", "/hooks", Object.fromEntries(new FormData(form))); form.reset(); await list.reload(); }); }}><label>Nom<input name="name" required maxLength={80} placeholder="Astreinte" /></label><label className="grow">Adresse<input name="url" type="url" required placeholder="https://" /></label><label>Secret de signature (facultatif)<input name="secret" autoComplete="off" /></label><button disabled={busy}>Ajouter</button></form>
      <ErrorText error={error} />
    </>
  );
}
