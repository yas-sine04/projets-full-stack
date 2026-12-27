import { useEffect, useState } from "react";
import { api, messageOf, type PublicMonitor } from "./api";
import { dateTime, duration, percent } from "./format";
import { Badge } from "./parts";

export function Status() {
  const [data, setData] = useState<{ monitors: PublicMonitor[]; updatedAt: number }>();
  const [error, setError] = useState("");
  useEffect(() => {
    const load = () => api.status().then((d) => { setData(d); setError(""); }, (e) => setError(messageOf(e)));
    void load();
    const timer = setInterval(load, 30_000);
    return () => clearInterval(timer);
  }, []);

  const down = data?.monitors.filter((m) => m.state === "down").length ?? 0;
  return (
    <main className="status">
      {error && <p role="alert" className="error">{error}</p>}
      {data && (
        <>
          <h1>
            {data.monitors.length === 0 ? "Aucun service publié"
              : down === 0 ? "Tous les services fonctionnent"
              : down === 1 ? "Un service est en panne" : `${down} services sont en panne`}
          </h1>
          <p>Mis à jour le {dateTime(data.updatedAt)}</p>
          <ul>
            {data.monitors.map((m, i) => (
              <li key={i}>
                <header><h2>{m.name}</h2><Badge state={m.state} /></header>
                {m.incidentSince && <p>En panne depuis {duration(Date.now() - m.incidentSince)}</p>}
                <Days days={m.days} />
                <p className="caption"><span>30 derniers jours</span><span>Disponibilité {percent(m.uptime)}</span></p>
              </li>
            ))}
          </ul>
        </>
      )}
    </main>
  );
}

function Days({ days }: { days: PublicMonitor["days"] }) {
  const describe = (d: PublicMonitor["days"][number]) =>
    `${new Date(d.at).toLocaleDateString("fr-FR", { day: "numeric", month: "long", timeZone: "UTC" })} : ${d.uptime === null ? "aucune mesure" : percent(d.uptime)}`;
  return (
    <ol className="days" aria-label="Disponibilité par jour">
      {days.map((d) => (
        <li key={d.at} className={d.uptime === null ? "none" : d.uptime >= 0.999 ? "good" : d.uptime >= 0.95 ? "partial" : "bad"}>
          <span>{describe(d)}</span>
        </li>
      ))}
    </ol>
  );
}
