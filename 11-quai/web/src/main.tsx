import "@fontsource-variable/overpass";
import "./style.css";
import { StrictMode, useEffect, useState } from "react";
import { createRoot } from "react-dom/client";
import { AgentsPage } from "./Agents";
import { call, ErrorText, setSignedOutHandler, useLocation } from "./lib";
import { NetworkContext, useLiveNetwork } from "./network";
import { SignIn, StationPage, TrafficPage } from "./Pages";
import { SearchPage } from "./Search";
import type { Agent } from "./types";

function App() {
  const { network, error, retry } = useLiveNetwork();
  const [agent, setAgent] = useState<Agent | null>();
  const { pathname } = useLocation();
  useEffect(() => {
    setSignedOutHandler(() => setAgent(null));
    call<Partial<Agent>>("GET", "/session").then((s) => setAgent(s.id === undefined ? null : (s as Agent))).catch(() => setAgent(null));
  }, []);
  const [, root, section] = pathname.split("/");
  const link = (href: string, name: string, on: boolean) => <a href={href} aria-current={on ? "page" : undefined}>{name}</a>;
  return (
    <>
      <a className="skip" href="#contenu">Aller au contenu</a>
      <header className="top"><a className="brand" href="/">Quai</a><nav aria-label="Principale">{link("/", "Itinéraires", pathname === "/")}{link("/arret", "Départs", root === "arret")}{link("/trafic", "Trafic", root === "trafic")}{link("/agents/perturbations", "Agents", root === "agents")}</nav></header>
      {!network ? <main id="contenu" className="page">{error ? <><ErrorText error={error} /><div><button onClick={retry}>Réessayer</button></div></> : <p role="status" className="muted">Chargement du réseau…</p>}</main> : (
        <NetworkContext value={network}>
          {pathname === "/" ? <main id="contenu" tabIndex={-1}><SearchPage /></main> : root === "arret" ? <StationPage /> : root === "trafic" ? <TrafficPage /> : root === "agents" ? agent === undefined ? null : agent ? <AgentsPage section={section ?? ""} agent={agent} onSignedOut={() => setAgent(null)} refresh={retry} /> : <SignIn onSignedIn={(a) => { setAgent(a); retry(); }} /> : <main id="contenu" className="page"><h1>Page introuvable</h1><p><a href="/">Chercher un itinéraire</a></p></main>}
        </NetworkContext>
      )}
    </>
  );
}

createRoot(document.getElementById("root")!).render(<StrictMode><App /></StrictMode>);
