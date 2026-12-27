import "@fontsource-variable/archivo";
import "./style.css";
import { type FormEvent, StrictMode, useCallback, useEffect, useRef, useState } from "react";
import { createRoot } from "react-dom/client";
import { api, ApiError, messageOf, type Monitor, setSignedOutHandler } from "./api";
import { Detail } from "./Detail";
import { percent } from "./format";
import { MonitorForm } from "./MonitorForm";
import { Badge, Link, navigate, Recent, usePath } from "./parts";
import { Status } from "./Status";

function Login({ onDone }: { onDone: () => void }) {
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  async function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const password = String(new FormData(e.currentTarget).get("password"));
    setBusy(true);
    try {
      await api.login(password);
      onDone();
    } catch (err) {
      setError(messageOf(err));
      setBusy(false);
    }
  }
  return (
    <main className="login">
      <h1>Vigie</h1>
      <p>Connectez-vous pour gérer les sondes.</p>
      <form onSubmit={submit}>
        <label>Mot de passe<input name="password" type="password" required autoFocus autoComplete="current-password" /></label>
        {error && <p role="alert" className="error">{error}</p>}
        <button className="primary" disabled={busy}>Me connecter</button>
      </form>
      <p><Link to="/status">Voir la page d'état publique</Link></p>
    </main>
  );
}

function Console() {
  const path = usePath();
  const [monitors, setMonitors] = useState<Monitor[]>();
  const [error, setError] = useState("");
  const [live, setLive] = useState(true);
  const [adding, setAdding] = useState(false);
  const latest = useRef(0);

  const reload = useCallback(async () => {
    const call = ++latest.current;
    try {
      const { monitors } = await api.monitors();
      if (call !== latest.current) return;
      setMonitors(monitors);
      setError("");
    } catch (e) {
      if (call === latest.current) setError(messageOf(e));
    }
  }, []);

  useEffect(() => {
    void reload();
    let timer: ReturnType<typeof setTimeout> | undefined;
    const source = new EventSource("/api/events");
    // À chaque (re)connexion on recharge : des changements ont pu survenir pendant la coupure.
    source.onopen = () => { setLive(true); void reload(); };
    source.onerror = () => setLive(false);
    // Les rafales de mesures sont regroupées en un seul rechargement.
    source.addEventListener("monitor", () => {
      timer ??= setTimeout(() => { timer = undefined; void reload(); }, 300);
    });
    return () => { source.close(); clearTimeout(timer); };
  }, [reload]);

  const id = Number(/^\/sondes\/(\d+)$/.exec(path)?.[1]);
  const selected = monitors?.find((m) => m.id === id);
  const down = monitors?.filter((m) => m.state === "down" && !m.paused).length ?? 0;

  return (
    <>
      <header className="top">
        <Link to="/" className="brand">Vigie</Link>
        <Link to="/status">Page d'état</Link>
        <button onClick={() => api.logout().then(() => location.assign("/"), (e) => setError(messageOf(e)))}>Se déconnecter</button>
      </header>
      {!live && <p role="status" className="offline">Connexion en direct interrompue, nouvelle tentative en cours.</p>}
      {error && <p role="alert" className="error">{error}</p>}
      {monitors && id > 0 && !selected && <main><h1>Sonde introuvable</h1><p><Link to="/">Toutes les sondes</Link></p></main>}
      {selected && <Detail key={selected.id} monitor={selected} reload={reload} />}
      {monitors && !id && (
        <main>
          <header className="page-head">
            <h1>{monitors.length === 0 ? "Sondes" : down === 0 ? "Aucune panne en cours" : `${down} panne${down > 1 ? "s" : ""} en cours`}</h1>
            <button className="primary" onClick={() => setAdding(true)}>Ajouter une sonde</button>
          </header>
          {monitors.length === 0 ? (
            <p className="empty">Ajoutez l'adresse d'un premier site à surveiller.</p>
          ) : (
            <ul className="monitors">
              {monitors.map((m) => (
                <li key={m.id}>
                  <Badge state={m.state} paused={m.paused} />
                  <div className="name"><Link to={`/sondes/${m.id}`}>{m.name}</Link><span>{m.state === "down" && !m.paused ? m.lastError || m.url : m.url}</span></div>
                  <Recent checks={m.recent} />
                  <div className="uptime"><strong>{percent(m.uptime)}</strong><span>sur 24 h</span></div>
                </li>
              ))}
            </ul>
          )}
        </main>
      )}
      {adding && <MonitorForm onClose={() => setAdding(false)} onSaved={async (m) => { setAdding(false); await reload(); navigate(`/sondes/${m.id}`); }} />}
    </>
  );
}

function App() {
  const path = usePath();
  const [signedIn, setSignedIn] = useState<boolean>();
  const [failure, setFailure] = useState("");
  const isPublic = path === "/status";
  useEffect(() => {
    if (isPublic) return;
    setSignedOutHandler(() => setSignedIn(false));
    api.session().then(() => setSignedIn(true), (e) => {
      if (!(e instanceof ApiError && e.status === 401)) setFailure(messageOf(e));
    });
  }, [isPublic]);

  if (isPublic) return <Status />;
  if (failure) return <main className="login"><p role="alert" className="error">{failure}</p><button onClick={() => location.reload()}>Réessayer</button></main>;
  if (signedIn === undefined) return null;
  return signedIn ? <Console /> : <Login onDone={() => setSignedIn(true)} />;
}

createRoot(document.getElementById("root")!).render(<StrictMode><App /></StrictMode>);
