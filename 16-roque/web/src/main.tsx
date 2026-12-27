import "@fontsource-variable/familjen-grotesk";
import "./style.css";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { createRoot } from "react-dom/client";
import type { Letters } from "./chess";
import { GamePage } from "./Game";
import { ChallengePage, Home } from "./Home";
import { call, connect, ErrorText, go, reconnect, useLinked, useLive, useLocation, useTitle } from "./lib";
import { Leaders, ProfilePage, SignIn } from "./People";
import { member, type Player, type Rating, SessionContext } from "./session";
import { Exercises, Explore } from "./Study";

function App() {
  const [state, setState] = useState<{ me: Player | null; ratings: Record<string, Rating | null> | null }>();
  const [error, setError] = useState<unknown>();
  const [asking, setAsking] = useState(false);
  const current = useRef<Player | null>(null);
  const load = useCallback(async () => { const s = await call<{ player: Player | null; ratings: Record<string, Rating | null> | null }>("GET", "/session"); current.current = s.player; setState({ me: s.player, ratings: s.ratings }); }, []);
  const begin = useCallback(() => { setError(undefined); load().then(connect, setError); }, [load]);
  useEffect(begin, [begin]);
  const ensure = useCallback(async () => {
    if (current.current) return current.current;
    const { player } = await call<{ player: Player }>("POST", "/guest");
    current.current = player;
    setState({ me: player, ratings: null });
    await reconnect();
    return player;
  }, []);
  const setLetters = useCallback((letters: Letters) => { setState((s) => s && { ...s, me: s.me && { ...s.me, letters } }); localStorage.setItem("roque.lettres", letters); if (current.current) void call("PUT", "/letters", { letters }).catch(() => {}); }, []);
  const letters: Letters = state?.me?.letters ?? (localStorage.getItem("roque.lettres") === "en" ? "en" : "fr");
  const session = useMemo(() => ({ me: state?.me ?? null, ratings: state?.ratings ?? null, reload: load, ensure, signIn: () => setAsking(true), letters, setLetters }), [state, load, ensure, letters, setLetters]);
  if (error) return <main className="alone"><h1>Roque</h1><ErrorText error={error} /><button className="primary" onClick={begin}>Réessayer</button></main>;
  if (!state) return <main className="alone"><p role="status" className="muted">On remonte la pendule…</p></main>;
  return <SessionContext.Provider value={session}><Frame />{asking && <SignIn close={() => setAsking(false)} done={async () => { await load(); await reconnect(); }} />}</SessionContext.Provider>;
}

function Frame() {
  const url = useLocation(), [, page, id] = url.pathname.split("/"), linked = useLinked();
  useLive(null, (m) => { if (m.type === "start" && ["/", "/defi"].some((p) => location.pathname === p || location.pathname.startsWith("/defi/"))) go(`/partie/${m.game}`); });
  return <><Top page={page ?? ""} />{!linked && <p className="offline" role="alert">Liaison perdue. Nouvel essai en cours…</p>}<Page page={page ?? ""} id={id ? decodeURIComponent(id) : ""} /></>;
}
function Page({ page, id }: { page: string; id: string }) {
  if (page === "") return <Home />;
  if (page === "partie" && id) return <GamePage key={id} id={id} />;
  if (page === "defi" && id) return <ChallengePage key={id} id={id} />;
  if (page === "analyse") return <Explore />;
  if (page === "exercices") return <Exercises />;
  if (page === "classement") return <Leaders />;
  if (page === "joueur" && id) return <ProfilePage key={id} name={id} />;
  return <Lost />;
}
function Lost() { useTitle("Page introuvable"); return <main className="alone"><h1>Case vide</h1><p>Il n'y a rien à cette adresse.</p><a className="button primary" href="/">Retour au salon</a></main>; }

function Top({ page }: { page: string }) {
  return <SessionContext.Consumer>{({ me, signIn, letters, setLetters, reload }) => (
    <header className="top">
      <a href="/" className="brand" aria-label="Roque, accueil"><svg viewBox="0 0 26 26" aria-hidden="true"><circle cx="13" cy="14" r="10.5" /><path d="M13 14V6M13 14l-5 3" /><path className="flag" d="M13 5h8l-2 2.3 2 2.3h-8z" /></svg>Roque</a>
      <nav aria-label="Principal">{([["", "/", "Jouer"], ["exercices", "/exercices", "Exercices"], ["analyse", "/analyse", "Analyse"], ["classement", "/classement", "Classement"]] as const).map(([k, to, text]) => <a key={k} href={to} aria-current={page === k ? "page" : undefined}>{text}</a>)}</nav>
      <div className="me">
        <button className="ghost letters" title="Lettres des pièces" aria-label={`Notation ${letters === "fr" ? "française" : "anglaise"}, changer`} onClick={() => setLetters(letters === "fr" ? "en" : "fr")}>{letters === "fr" ? "RDTFC" : "KQRBN"}</button>
        {member(me) ? <><a href={`/joueur/${encodeURIComponent(me!.name)}`} className="name">{me!.name}</a><button className="ghost" onClick={() => void call("DELETE", "/session").catch(() => {}).then(async () => { go("/"); await reload(); await reconnect(); })}>Quitter</button></> : <>{me && <span className="name muted">{me.name.split(".")[0]}</span>}<button onClick={signIn}>Se connecter</button></>}
      </div>
    </header>
  )}</SessionContext.Consumer>;
}

createRoot(document.getElementById("root")!).render(<App />);
