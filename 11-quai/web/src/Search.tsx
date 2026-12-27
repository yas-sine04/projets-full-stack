import { useEffect, useState } from "react";
import { ErrorText, go, plural, query, useData, useLocation, useTitle } from "./lib";
import { Badge, Late, NoticeText, useNetwork } from "./network";
import { NetworkMap } from "./NetworkMap";
import { StationInput } from "./StationInput";
import { between, duration, now } from "./time";
import type { Answer, Journey, Leg, Point } from "./types";

/** La question est dans l'adresse de la page : elle se partage, se garde et se retrouve avec « précédent ». */
export function SearchPage() {
  const { atlas, station, clock, notices, tick } = useNetwork();
  const { searchParams } = useLocation();
  const get = (name: string) => searchParams.get(name) ?? "";
  const from = get("de"), to = get("vers"), when = get("quand"), arrive = get("sens") === "arrivee", wheels = get("fauteuil") === "oui";
  const [minute, setMinute] = useState(0);
  useEffect(() => { const t = setInterval(() => setMinute((m) => m + 1), 60_000); return () => clearInterval(t); }, []);
  const change = (values: Record<string, string>, replace = false) => go(`/${query({ de: from, vers: to, quand: when, sens: arrive ? "arrivee" : "", fauteuil: wheels ? "oui" : "", ...values })}`, replace);
  const ask = query({ from, to, at: when || clock.local(now()), by: arrive ? "arrive" : "", accessible: wheels ? "true" : "" });
  const answer = useData<Answer>(from && to ? `/journeys${ask}` : null);
  const [chosen, setChosen] = useState<number>();
  // Garde la dernière réponse à la même question pendant qu'une annonce la fait relire.
  const subject = [from, to, when, arrive, wheels].join("|");
  const [kept, setKept] = useState<{ subject: string; data: Answer }>();
  useEffect(() => { if (answer.data) setKept({ subject, data: answer.data }); }, [answer.data, subject]);
  useEffect(() => { void answer.reload(); }, [tick, minute]); // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => setChosen(undefined), [subject]);
  const data = answer.data ?? (kept?.subject === subject ? kept.data : undefined);
  const open = chosen !== undefined ? data?.journeys.find((j) => j.depart === chosen) : undefined;

  const point = (text: string): Point | undefined => {
    const s = station.get(text.replace(/^stop:/, ""));
    if (s) return s;
    const [lat, lon] = text.split(",").map(Number);
    return lat !== undefined && lon !== undefined && !Number.isNaN(lat + lon) ? { name: "Point sur la carte", lat, lon } : undefined;
  };
  const start = point(from), end = point(to);
  useTitle(start && end ? `${start.name} – ${end.name}` : "Itinéraires");
  const lines = new Set(data?.journeys.flatMap((j) => j.legs.map((l) => l.line)));
  const places = new Set([from.replace(/^stop:/, ""), to.replace(/^stop:/, "")]);
  const useful = notices.filter((n) => !n.unknown && (n.kind === "INFO" ? n.line === null || lines.has(n.line) : n.kind === "CLOSE" && places.has(n.station ?? "")));

  return (
    <div className="search">
      <div className="side">
        <h1 className="hidden">Trouver un itinéraire</h1>
        <form onSubmit={(e) => e.preventDefault()}>
          <div className="trip">
            <StationInput label="Départ" value={from} shown={start?.name ?? ""} placeholder="Un arrêt, ou un point de la carte" onPick={(s) => change({ de: s ? `stop:${s.id}` : "" })} />
            <StationInput label="Arrivée" value={to} shown={end?.name ?? ""} placeholder="Un arrêt, ou un point de la carte" onPick={(s) => change({ vers: s ? `stop:${s.id}` : "" })} />
            <button type="button" className="swap" aria-label="Inverser le départ et l'arrivée" onClick={() => change({ de: to, vers: from })}>⇅</button>
          </div>
          <div className="row">
            <label>Quand<select value={when ? (arrive ? "arrive" : "depart") : "now"} onChange={(e) => change(e.target.value === "now" ? { quand: "", sens: "" } : { quand: when || clock.local(now()), sens: e.target.value === "arrive" ? "arrivee" : "" })}><option value="now">Partir maintenant</option><option value="depart">Partir à</option><option value="arrive">Arriver avant</option></select></label>
            {when && <label>Date et heure<input type="datetime-local" value={when} min={`${atlas.starts}T00:00`} max={`${atlas.ends}T23:59`} onChange={(e) => e.target.value && change({ quand: e.target.value }, true)} /></label>}
          </div>
          <label className="check"><input type="checkbox" checked={wheels} onChange={(e) => change({ fauteuil: e.target.checked ? "oui" : "" })} />Trajet accessible en fauteuil roulant</label>
        </form>
        {useful.map((n) => <div key={n.id} className="notice"><NoticeText notice={n} /></div>)}
        {!data && <ErrorText error={answer.error} />}
        {from && to && !data && !answer.error && <p role="status" className="muted">Recherche…</p>}
        {data && <Results answer={data} asked={(when || clock.local(now())).slice(0, 10)} open={open} toggle={(j) => setChosen(open === j ? undefined : j.depart)} />}
        {!(from && to) && <p className="hint">{plural(atlas.lines.length, "ligne")}, {plural(atlas.stations.length, "arrêt")}. Les retards et les fermetures signalés sont pris en compte dans les réponses.</p>}
      </div>
      <NetworkMap journey={open} ends={[start, end].filter((p) => p !== undefined)} pick={(role, place) => change(role === "from" ? { de: place } : { vers: place })} />
    </div>
  );
}

function Results({ answer, asked, open, toggle }: { answer: Answer; asked: string; open?: Journey; toggle: (j: Journey) => void }) {
  const { clock } = useNetwork();
  const quickest = Math.min(...answer.journeys.map((j) => j.arrive - j.depart));
  return (
    <section aria-label="Itinéraires" className="results">
      {answer.walk !== null && <p className="walking">À pied : environ {duration(answer.walk)}.</p>}
      {answer.journeys.length === 0 && (answer.walk === null ? <p className="empty">Aucun trajet dans les 24 heures. Essayez une autre date, ou un arrêt voisin.</p> : <p className="muted">Aucun véhicule ne va plus vite.</p>)}
      <ol>{answer.journeys.map((j) => {
        const late = Math.max(0, ...j.legs.map((l) => l.late));
        return (
          <li key={`${j.depart}-${j.arrive}-${j.rides}`} className={open === j ? "open" : undefined}>
            <button className="summary" aria-expanded={open === j} onClick={() => toggle(j)}>
              <span className="hours">{clock.hour(j.depart)}<span className="hidden"> à </span><span aria-hidden="true"> → </span>{clock.hour(j.arrive)}</span><span className="long">{between(j.depart, j.arrive)}</span>
              <span className="badges">{j.legs.filter((l) => l.mode === "RIDE").map((l, i) => <Badge key={i} id={l.line} />)}</span>
              <span className="muted">{j.rides === 1 ? "Direct" : plural(j.rides - 1, "changement")}{j.arrive - j.depart === quickest && answer.journeys.length > 1 && ", le plus rapide"}{clock.local(j.depart).slice(0, 10) !== asked && `, ${clock.day(j.depart)}`} <Late seconds={late} /></span>
            </button>
            {open === j && <Steps journey={j} />}
          </li>
        );
      })}</ol>
    </section>
  );
}

const Steps = ({ journey }: { journey: Journey }) => <ol className="steps">{journey.legs.map((l, i) => l.mode === "WALK" ? <Walk key={i} leg={l} /> : <Ride key={i} leg={l} />)}</ol>;

function Walk({ leg }: { leg: Leg }) {
  return <li className="on-foot"><p>Marcher {duration(leg.arrive - leg.depart)}{leg.from.name !== leg.to.name && ` jusqu'à ${leg.to.name}`}</p></li>;
}

function Ride({ leg }: { leg: Leg }) {
  const { clock, line } = useNetwork();
  const first = leg.calls[0]!, last = leg.calls.at(-1)!, middle = leg.calls.slice(1, -1);
  return (
    <li className="aboard" style={{ borderColor: `#${line.get(leg.line!)?.color}` }}>
      <p className="call"><b>{clock.hour(leg.depart)}</b> <a href={`/arret${query({ id: first.station })}`}>{first.name}</a>{first.platform && <small> quai {first.platform}</small>} <Late seconds={leg.late} /></p>
      <p><Badge id={leg.line} /> vers {leg.headsign}</p>
      {middle.length > 0 ? <details><summary>{plural(leg.calls.length - 1, "arrêt")}, {between(leg.depart, leg.arrive)}</summary><ul>{middle.map((c, i) => <li key={i}>{clock.hour(c.depart)} {c.name}</li>)}</ul></details> : <p className="muted">1 arrêt, {between(leg.depart, leg.arrive)}</p>}
      <p className="call"><b>{clock.hour(leg.arrive)}</b> {last.name}</p>
    </li>
  );
}
