import "@fontsource-variable/hanken-grotesk";
import "./style.css";
import { StrictMode, useCallback, useEffect, useState } from "react";
import { createRoot } from "react-dom/client";
import { type AlertsData, AlertsPage } from "./Alerts";
import { DashboardPage, DashboardsPage } from "./Dashboards";
import { ExplorePage } from "./Explore";
import { call, ErrorText, go, plural, setSignedOutHandler, useAction, useData, useLocation, useTitle } from "./lib";
import { SettingsPage, SourcesPage } from "./Sources";

function App() {
  const [signedIn, setSignedIn] = useState<boolean>();
  const [error, setError] = useState<unknown>();
  const check = useCallback(() => { setError(undefined); call<{ signedIn: boolean }>("GET", "/session").then((s) => setSignedIn(s.signedIn)).catch(setError); }, []);
  useEffect(() => { setSignedOutHandler(() => setSignedIn(false)); check(); }, [check]);
  if (error) return <main className="door"><h1>Pouls</h1><ErrorText error={error} /><button onClick={check}>Réessayer</button></main>;
  if (signedIn === undefined) return null;
  return signedIn ? <Inside signedOut={() => setSignedIn(false)} /> : <SignIn done={() => setSignedIn(true)} />;
}

function SignIn({ done }: { done: () => void }) {
  const { busy, error, run } = useAction();
  useTitle("Connexion");
  return (
    <main className="door"><div className="brand"><img src="/icon.svg" alt="" width={44} height={44} /><h1>Pouls</h1></div><p>Les mesures de vos serveurs et de vos applications, et une alerte quand ça s'emballe.</p>
      <form className="stack" onSubmit={(e) => { e.preventDefault(); const password = new FormData(e.currentTarget).get("password"); void run(async () => { await call("POST", "/session", { password }); done(); }); }}>
        <label>Mot de passe<input name="password" type="password" required autoFocus autoComplete="current-password" /></label><ErrorText error={error} /><button className="primary" disabled={busy}>Entrer</button></form></main>
  );
}

function Inside({ signedOut }: { signedOut: () => void }) {
  const { pathname } = useLocation();
  const alerts = useData<AlertsData>("/alerts");
  const { busy, run } = useAction();
  useEffect(() => { const t = setInterval(() => { if (!document.hidden) void alerts.reload(); }, 10_000); return () => clearInterval(t); }, [alerts.reload]);
  const boards = useData<{ id: string }[]>(pathname === "/" ? "/dashboards" : null);
  useEffect(() => { if (boards.data) go(boards.data[0] ? `/tableaux/${boards.data[0].id}` : "/sources", true); }, [boards.data]);
  const current = alerts.data?.incidents.filter((i) => i.end === 0).length ?? 0, board = /^\/tableaux\/([\w-]+)$/.exec(pathname)?.[1];
  const link = (href: string, text: string) => <a href={href} aria-current={pathname.startsWith(href) ? "page" : undefined}>{text}</a>;
  return (
    <>
      <a className="skip" href="#contenu">Aller au contenu</a>
      <header><a className="brand" href="/"><img src="/icon.svg" alt="" width={30} height={30} />Pouls</a>
        <nav aria-label="Principale">{link("/tableaux", "Tableaux")}{link("/explorer", "Explorer")}{link("/alertes", "Alertes")}{link("/sources", "Sources")}{link("/reglages", "Réglages")}</nav>
        <a className={current ? "beat ill" : "beat"} href="/alertes"><Trace ill={current > 0} />{alerts.error ? "État inconnu" : current ? plural(current, "alerte") + " en cours" : "Tout va bien"}</a>
        <button className="link" disabled={busy} onClick={() => void run(async () => { await call("DELETE", "/session"); signedOut(); })}>Se déconnecter</button></header>
      {pathname === "/" ? null : board ? <DashboardPage id={board} /> : pathname === "/tableaux" ? <DashboardsPage /> : pathname === "/explorer" ? <ExplorePage /> : pathname === "/alertes" ? <AlertsPage data={alerts} reload={alerts.reload} /> : pathname === "/sources" ? <SourcesPage /> : pathname === "/reglages" ? <SettingsPage /> : <Missing />}
    </>
  );
}

/** Le pouls du parc : régulier quand tout va bien, affolé sinon. */
const Trace = ({ ill }: { ill: boolean }) => <svg width="84" height="26" viewBox="0 0 84 26" aria-hidden="true"><path d={ill ? "M0 14h4l4-9 5 17 5-19 5 20 4-15 5 12 5-19 6 21 5-17 5 14 5-19 5 18 5-10 4 6h12" : "M0 15h12l3-4 3 4h2l3-12 4 19 3-7h20l3-4 3 4h2l3-12 4 19 3-7h13"} /></svg>;

function Missing() {
  useTitle("Introuvable");
  return <main id="contenu" tabIndex={-1} className="page"><h1>Introuvable</h1><p>Cette page n'existe pas.</p><p><a href="/tableaux">Voir les tableaux</a></p></main>;
}

createRoot(document.getElementById("root")!).render(<StrictMode><App /></StrictMode>);
