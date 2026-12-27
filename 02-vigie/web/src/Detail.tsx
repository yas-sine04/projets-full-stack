import { useEffect, useState } from "react";
import { api, type History, messageOf, type Monitor, type Range } from "./api";
import { dateTime, duration, percent } from "./format";
import { LatencyChart } from "./LatencyChart";
import { MonitorForm } from "./MonitorForm";
import { Badge, Link, Modal, navigate } from "./parts";

const RANGES: [Range, string][] = [["1h", "1 heure"], ["24h", "24 heures"], ["7d", "7 jours"], ["30d", "30 jours"]];

export function Detail({ monitor: m, reload }: { monitor: Monitor; reload: () => Promise<void> }) {
  const [range, setRange] = useState<Range>("24h");
  const [history, setHistory] = useState<History>();
  const [loaded, setLoaded] = useState<Range>();
  const [error, setError] = useState("");
  const [dialog, setDialog] = useState<"edit" | "delete">();

  // lastCheckedAt change à chaque mesure reçue en direct : l'historique suit.
  useEffect(() => {
    let current = true;
    api.history(m.id, range).then(
      (h) => {
        if (!current) return;
        setHistory(h);
        setLoaded(range);
        setError("");
      },
      (e) => current && setError(messageOf(e)),
    );
    return () => { current = false; };
  }, [m.id, m.lastCheckedAt, range]);

  const act = (action: () => Promise<unknown>) => () => action().catch((e) => setError(messageOf(e)));
  const certDays = m.certExpiresAt === null ? null : Math.floor((m.certExpiresAt - Date.now()) / 86_400_000);
  const total = history?.buckets.reduce((n, b) => n + b.total, 0) ?? 0;
  const failed = history?.buckets.reduce((n, b) => n + b.failed, 0) ?? 0;

  return (
    <main>
      <p><Link to="/">Toutes les sondes</Link></p>
      <header className="page-head">
        <div>
          <h1>{m.name}</h1>
          <p><a href={m.url} target="_blank" rel="noreferrer">{m.url}</a></p>
        </div>
        <button onClick={act(() => api.check(m.id))} disabled={m.paused}>Vérifier maintenant</button>
        <button onClick={() => setDialog("edit")}>Modifier</button>
        <button className="danger" onClick={() => setDialog("delete")}>Supprimer</button>
      </header>
      {error && <p role="alert" className="error">{error}</p>}
      <dl className="facts">
        <div><dt>État</dt><dd><Badge state={m.state} paused={m.paused} /></dd></div>
        <div><dt>Dernière vérification</dt><dd>{m.lastCheckedAt ? dateTime(m.lastCheckedAt) : "Aucune"}</dd></div>
        {m.lastError && <div><dt>Dernier échec constaté</dt><dd>{m.lastError}</dd></div>}
        {certDays !== null && <div><dt>Certificat TLS</dt><dd>{certDays < 0 ? "Expiré" : `Expire dans ${certDays} jour${certDays > 1 ? "s" : ""}`}</dd></div>}
      </dl>

      <div className="ranges" role="group" aria-label="Période">
        {RANGES.map(([r, label]) => <button key={r} aria-pressed={r === range} onClick={() => setRange(r)}>{label}</button>)}
      </div>
      <section className="panel" aria-busy={loaded !== range}>
        <header><h2>Latence moyenne</h2>{total > 0 && <p>Disponibilité {percent(1 - failed / total)}</p>}</header>
        {history && <LatencyChart history={history} />}
      </section>
      <section className="panel">
        <header><h2>Incidents</h2><p>20 derniers</p></header>
        {history?.incidents.length === 0 && <p className="empty">Aucun incident enregistré.</p>}
        <ul className="incidents">
          {history?.incidents.map((i) => (
            <li key={i.id}>
              <strong>{i.cause}</strong>
              <span>{dateTime(i.startedAt)}</span>
              <span>{i.resolvedAt ? `Résolu après ${duration(i.resolvedAt - i.startedAt)}` : "En cours"}</span>
            </li>
          ))}
        </ul>
      </section>

      {dialog === "edit" && <MonitorForm monitor={m} onClose={() => setDialog(undefined)} onSaved={() => { setDialog(undefined); void reload(); }} />}
      {dialog === "delete" && (
        <Modal title={`Supprimer ${m.name} ?`} onClose={() => setDialog(undefined)}>
          <p>Ses mesures et ses incidents seront définitivement effacés.</p>
          <div className="actions">
            <button onClick={() => setDialog(undefined)}>Conserver</button>
            <button
              className="danger"
              onClick={act(async () => {
                await api.remove(m.id).catch((e) => { setDialog(undefined); throw e; });
                navigate("/");
                await reload();
              })}
            >Supprimer la sonde</button>
          </div>
        </Modal>
      )}
    </main>
  );
}
