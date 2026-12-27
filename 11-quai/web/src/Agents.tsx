import { type FormEvent, useState } from "react";
import { call, ErrorText, go, Loaded, plural, query, useAction, useData, useTitle } from "./lib";
import { NoticeText, useNetwork } from "./network";
import { StationInput } from "./StationInput";
import { dayName, now } from "./time";
import { type Agent, type Call, MODES, type Notice } from "./types";

const TABS = [["perturbations", "Perturbations"], ["horaires", "Horaires"], ["equipe", "Équipe"]] as const;

export function AgentsPage({ section, agent, onSignedOut, refresh }: { section: string; agent: Agent; onSignedOut: () => void; refresh: () => void }) {
  const { busy, run } = useAction();
  return (
    <main id="contenu" tabIndex={-1} className="page">
      <div className="line"><h1>Espace des agents</h1><p>{agent.name} <button className="link" disabled={busy} onClick={() => void run(async () => { await call("DELETE", "/session"); onSignedOut(); go("/"); })}>Se déconnecter</button></p></div>
      <nav className="tabs" aria-label="Agents">{TABS.map(([key, name]) => <a key={key} href={`/agents/${key}`} aria-current={section === key ? "page" : undefined}>{name}</a>)}</nav>
      {section === "horaires" ? <Feeds refresh={refresh} /> : section === "equipe" ? <Team me={agent} /> : <Disruptions />}
    </main>
  );
}

const KINDS = [["DELAY", "Course en retard"], ["CANCEL", "Course supprimée"], ["CLOSE", "Arrêt fermé"], ["INFO", "Message"]] as const;

function Disruptions() {
  const { tick } = useNetwork();
  const list = useData<Notice[]>(`/disruptions?v=${tick}`);
  const [kind, setKind] = useState<Notice["kind"]>("DELAY");
  const [round, setRound] = useState(0);
  const [saved, setSaved] = useState(false);
  const removal = useAction();
  useTitle("Perturbations");
  return (
    <>
      <section className="panel"><h2>Signaler</h2>
        <fieldset className="switch"><legend className="hidden">Type</legend>{KINDS.map(([k, name]) => <label key={k}><input type="radio" name="kind" checked={kind === k} onChange={() => { setKind(k); setSaved(false); }} />{name}</label>)}</fieldset>
        <Report key={`${kind}${round}`} kind={kind} saved={async () => { setRound((r) => r + 1); setSaved(true); await list.reload(); }} />
        {saved && <p role="status" className="done">C'est signalé. Les itinéraires en tiennent déjà compte.</p>}
      </section>
      <section><h2>En cours et à venir</h2><ErrorText error={removal.error} />
        <Loaded from={list}>{(all) => all.length === 0 ? <p className="empty">Aucune perturbation.</p> : <ul className="rows">{all.map((n) => (
          <li key={n.id} className="line"><div><NoticeText notice={n} />{n.unknown && <p className="error">Sans effet : les horaires en service ne connaissent pas cette course, cet arrêt ou cette ligne.</p>}</div>
            <button disabled={removal.busy} onClick={() => void removal.run(async () => { await call("DELETE", `/disruptions/${n.id}`); await list.reload(); })}>Lever</button></li>
        ))}</ul>}</Loaded></section>
    </>
  );
}

interface TripRow { id: string; headsign: string; date: string; depart: number; arrive: number; calls: Call[] }

function Report({ kind, saved }: { kind: Notice["kind"]; saved: () => Promise<void> }) {
  const { atlas, clock } = useNetwork();
  const { busy, error, run } = useAction();
  const [line, setLine] = useState("");
  const [date, setDate] = useState(() => clock.local(now()).slice(0, 10));
  const [trip, setTrip] = useState("");
  const [station, setStation] = useState("");
  const course = kind === "DELAY" || kind === "CANCEL";
  const trips = useData<TripRow[]>(course && line && date ? `/lines/${encodeURIComponent(line)}/trips${query({ date })}` : null);
  const today = clock.local(now()).slice(0, 10);
  // Aujourd'hui, une course déjà arrivée n'intéresse plus personne.
  const useful = trips.data?.filter((t) => t.date !== today || t.arrive > now() - 3600);
  const calls = useful?.find((t) => t.id === trip)?.calls;
  function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const form = Object.fromEntries(new FormData(e.currentTarget));
    void run(async () => {
      await call("POST", "/disruptions", { ...form, kind, station, line, date, trip, minutes: Number(form.minutes) });
      await saved();
    });
  }
  return (
    <form className="stack" onSubmit={submit}>
      {course && (
        <>
          <div className="row"><label>Ligne<select required value={line} onChange={(e) => { setLine(e.target.value); setTrip(""); }}><option value="">Choisir</option>{atlas.lines.map((l) => <option key={l.id} value={l.id}>{MODES[l.mode]} {l.name}</option>)}</select></label>
            <label>Jour<input type="date" required value={date} min={atlas.starts} max={atlas.ends} onChange={(e) => { setDate(e.target.value); setTrip(""); }} /></label></div>
          {line && <label>Course<select required value={trip} onChange={(e) => setTrip(e.target.value)}><option value="">{trips.data ? (useful!.length ? "Choisir le départ" : "Aucune course ce jour-là") : "Chargement…"}</option>{useful?.map((t) => <option key={t.id} value={t.id}>{clock.hour(t.depart)} {t.calls[0]!.name} vers {t.headsign}</option>)}</select></label>}
          <ErrorText error={trips.error} />
          {kind === "DELAY" && <div className="row"><label>Retard, en minutes<input name="minutes" type="number" min={1} max={600} required /></label>
            <label>À partir de<select name="from"><option value="">Le premier arrêt</option>{calls?.slice(1, -1).map((c, i) => <option key={i} value={c.stop}>{c.name}, {clock.hour(c.depart)}</option>)}</select></label></div>}
        </>
      )}
      {kind === "CLOSE" && <StationInput label="Arrêt" value={station} shown={atlas.stations.find((s) => s.id === station)?.name ?? ""} onPick={(s) => setStation(s?.id ?? "")} />}
      {kind === "INFO" && <label>Ligne<select value={line} onChange={(e) => setLine(e.target.value)}><option value="">Tout le réseau</option>{atlas.lines.map((l) => <option key={l.id} value={l.id}>{MODES[l.mode]} {l.name}</option>)}</select></label>}
      {!course && <div className="row"><label>Début<input name="starts" type="datetime-local" required defaultValue={clock.local(now())} /></label><label>Fin<input name="ends" type="datetime-local" required /></label></div>}
      <label>Message aux voyageurs{kind !== "INFO" && " (facultatif)"}<input name="message" maxLength={300} required={kind === "INFO"} autoComplete="off" /></label>
      <ErrorText error={error} />
      <div><button className="primary" disabled={busy}>Signaler</button></div>
    </form>
  );
}

interface Feed { id: number; name: string; importedAt: number; starts: string; ends: string; stops: number; lines: number; trips: number; warnings: { file: string; line: number; message: string; count: number }[]; active: boolean }

function Feeds({ refresh }: { refresh: () => void }) {
  const { clock, tick } = useNetwork();
  const list = useData<Feed[]>(`/feeds?v=${tick}`);
  const { busy, error, run } = useAction();
  const [added, setAdded] = useState(false);
  useTitle("Horaires");
  return (
    <>
      <section><h2>Importer</h2><p>Un fichier GTFS (.zip), le format que publient les réseaux. Il est contrôlé d'abord ; rien ne change pour les voyageurs tant que vous ne le mettez pas en service.</p>
        <div><label className="button primary file">{busy ? "Un instant…" : "Choisir un fichier"}<input type="file" accept=".zip" disabled={busy} onChange={(e) => { const file = e.target.files![0]; e.target.value = ""; if (file) { setAdded(false); void run(async () => { await call("POST", "/feeds", new Blob([file])); setAdded(true); await list.reload(); }); } }} /></label></div>
        {added && <p role="status" className="done">Fichier contrôlé et enregistré. Vérifiez-le ci-dessous, puis mettez-le en service.</p>}<ErrorText error={error} /></section>
      <section><h2>Horaires gardés</h2><Loaded from={list}>{(all) => <ul className="rows">{all.map((f) => (
        <li key={f.id}><div className="line"><div><h3>{f.name}</h3><p>Du {dayName(f.starts)} au {dayName(f.ends)} {f.ends.slice(0, 4)}</p><p className="muted">{plural(f.lines, "ligne")}, {plural(f.stops, "arrêt")}, {plural(f.trips, "course")}. Importé le {clock.day(f.importedAt)}.</p></div>
          {f.active ? <strong className="active">En service</strong> : <div className="row"><button className="primary" disabled={busy} onClick={() => void run(async () => { await call("POST", `/feeds/${f.id}/activate`); setAdded(false); await list.reload(); refresh(); })}>Mettre en service</button><button disabled={busy} onClick={() => { if (confirm("Supprimer ces horaires ?")) void run(async () => { await call("DELETE", `/feeds/${f.id}`); await list.reload(); }); }}>Supprimer</button></div>}</div>
          {f.warnings.length > 0 && <details><summary>{plural(f.warnings.length, "remarque")} sur ce fichier</summary><ul className="warnings">{f.warnings.map((w, i) => <li key={i}><b>{w.file}{w.line > 0 && `, ligne ${w.line}`}</b> : {w.message}{w.count > 1 && ` (${w.count.toLocaleString("fr-FR")} fois)`}</li>)}</ul></details>}</li>
      ))}</ul>}</Loaded></section>
    </>
  );
}

function Team({ me }: { me: Agent }) {
  const list = useData<Agent[]>("/agents");
  const { busy, error, run } = useAction();
  useTitle("Équipe");
  return (
    <>
      <ErrorText error={error} />
      <Loaded from={list}>{(all) => <ul className="rows">{all.map((a) => <li key={a.id} className="line"><div><span className="strong">{a.name}</span><p className="muted">{a.email}</p></div>{a.id !== me.id && <button disabled={busy} aria-label={`Retirer ${a.name}`} onClick={() => { if (confirm(`Retirer ${a.name} ?`)) void run(async () => { await call("DELETE", `/agents/${a.id}`); await list.reload(); }); }}>Retirer</button>}</li>)}</ul>}</Loaded>
      <section><h2>Ajouter</h2><form className="stack" onSubmit={(e) => { e.preventDefault(); const element = e.currentTarget; const body = Object.fromEntries(new FormData(element)); void run(async () => { await call("POST", "/agents", body); element.reset(); await list.reload(); }); }}>
        <label>Nom<input name="name" required maxLength={60} autoComplete="off" /></label><label>Adresse e-mail<input name="email" type="email" required autoComplete="off" /></label><label>Mot de passe provisoire<input name="password" type="password" minLength={10} required autoComplete="new-password" /><small>10 caractères au moins.</small></label><div><button className="primary" disabled={busy}>Ajouter</button></div></form></section>
    </>
  );
}
