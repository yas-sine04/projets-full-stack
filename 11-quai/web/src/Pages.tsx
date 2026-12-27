import { type FormEvent, useEffect, useState } from "react";
import { call, ErrorText, go, Loaded, query, useAction, useData, useLocation, useTitle } from "./lib";
import { Badge, Late, NoticeText, useNetwork } from "./network";
import { StationInput } from "./StationInput";
import { now } from "./time";
import type { Agent, Departure } from "./types";

/** Tableau des prochains départs d'un arrêt, tenu à jour. */
export function StationPage() {
  const { station, clock, tick, notices } = useNetwork();
  const id = useLocation().searchParams.get("id") ?? "";
  const known = station.get(id);
  const board = useData<{ name: string; departures: Departure[] }>(known ? `/stations/${encodeURIComponent(id)}/departures` : null);
  const [, setBeat] = useState(0);
  useEffect(() => { void board.reload(); }, [tick]); // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => { const t = setInterval(() => { setBeat((b) => b + 1); void board.reload(); }, 20_000); return () => clearInterval(t); }, [board.reload]); // eslint-disable-line react-hooks/exhaustive-deps
  useTitle(known?.name ?? "Prochains départs");
  const time = now();
  const wait = (d: Departure) => { const m = Math.floor((d.time - time) / 60); return m < 1 ? "à l'instant" : m < 60 ? `${m} min` : clock.hour(d.time); };
  return (
    <main id="contenu" tabIndex={-1} className="page">
      <h1>{known?.name ?? "Prochains départs"}</h1>
      <StationInput key={id} label="Arrêt" value={id} shown={known?.name ?? ""} placeholder="Nom de l'arrêt" onPick={(s) => s && go(`/arret${query({ id: s.id })}`)} />
      {id && !known && <p role="alert" className="error">Cet arrêt n'existe pas ou plus.</p>}
      {notices.filter((n) => n.kind === "CLOSE" && n.station === id).map((n) => <div key={n.id} className="notice"><NoticeText notice={n} /></div>)}
      {known && <p><a className="button" href={`/${query({ de: `stop:${id}` })}`}>Partir d'ici</a> <a className="button" href={`/${query({ vers: `stop:${id}` })}`}>Aller ici</a></p>}
      {known && <Loaded from={board}>{({ departures }) => departures.length === 0 ? <p className="empty">Aucun départ dans les prochaines 24 heures.</p> : (
        <table className="board"><caption className="hidden">Prochains départs</caption><thead><tr><th scope="col">Ligne</th><th scope="col">Direction</th><th scope="col" className="wide">Quai</th><th scope="col">Départ</th></tr></thead>
          <tbody>{departures.map((d) => (
            <tr key={`${d.trip} ${d.date} ${d.time}`} className={d.cancelled ? "cancelled" : undefined}><td><Badge id={d.line} /></td><td>{d.headsign}</td><td className="wide">{d.platform}</td>
              <td>{d.cancelled ? <><s>{clock.hour(d.time)}</s> <span className="late">supprimé</span></> : <><strong>{wait(d)}</strong> <span className="muted">{clock.hour(d.time)}</span> <Late seconds={d.late} /></>}</td></tr>
          ))}</tbody></table>
      )}</Loaded>}
    </main>
  );
}

export function TrafficPage() {
  const { notices, atlas } = useNetwork();
  useTitle("Info trafic");
  const shown = notices.filter((n) => !n.unknown);
  return (
    <main id="contenu" tabIndex={-1} className="page">
      <h1>Info trafic</h1>
      {shown.length === 0 ? <p className="empty">Aucune perturbation signalée sur le réseau {atlas.name}.</p> : <ul className="rows">{shown.map((n) => <li key={n.id}><NoticeText notice={n} /></li>)}</ul>}
    </main>
  );
}

export function SignIn({ onSignedIn }: { onSignedIn: (a: Agent) => void }) {
  const { busy, error, run } = useAction();
  useTitle("Espace des agents");
  return (
    <main id="contenu" tabIndex={-1} className="page">
      <h1>Espace des agents</h1>
      <p>Pour signaler une perturbation ou changer les horaires. Les voyageurs n'ont pas besoin de compte.</p>
      <form className="stack" onSubmit={(e: FormEvent<HTMLFormElement>) => { e.preventDefault(); const body = Object.fromEntries(new FormData(e.currentTarget)); void run(async () => onSignedIn(await call<Agent>("POST", "/session", body))); }}>
        <label>Adresse e-mail<input name="email" type="email" required autoComplete="username" /></label>
        <label>Mot de passe<input name="password" type="password" required autoComplete="current-password" /></label>
        <ErrorText error={error} />
        <div><button className="primary" disabled={busy}>Me connecter</button></div>
      </form>
    </main>
  );
}
