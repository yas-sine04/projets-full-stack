import { type FormEvent, useEffect, useState } from "react";
import { PACES, type Side, tempo, verdict } from "./chess";
import { call, day, ErrorText, Loaded, plural, query, useAction, useData, useTitle } from "./lib";
import { type Player, type Rating, useSession } from "./session";
import { Dialog, Icon } from "./ui";
import { result } from "./Game";

export function SignIn({ close, done }: { close: () => void; done: () => Promise<void> }) {
  const { me } = useSession();
  const [fresh, setFresh] = useState(false);
  const { busy, error, run } = useAction();
  const submit = (e: FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    const f = new FormData(e.currentTarget);
    void run(async () => { await call<{ player: Player }>("POST", fresh ? "/players" : "/session", { name: f.get("name"), password: f.get("password") }); await done(); close(); });
  };
  return (
    <Dialog title={fresh ? "Créer un compte" : "Se connecter"} close={close}>
      <form onSubmit={submit} className="form">
        <label>Nom<input name="name" required minLength={2} maxLength={20} autoComplete="username" autoFocus /></label>
        <label>Mot de passe<input name="password" type="password" required minLength={fresh ? 8 : 1} autoComplete={fresh ? "new-password" : "current-password"} /></label>
        {fresh && <p className="muted">Huit caractères au moins. {me?.guest ? "Les parties que vous venez de jouer seront gardées." : "Aucune adresse n'est demandée : un mot de passe oublié ne peut pas être retrouvé."}</p>}
        <ErrorText error={error} />
        <button className="primary" disabled={busy}>{fresh ? "Créer le compte" : "Se connecter"}</button>
        <button type="button" className="link" onClick={() => setFresh(!fresh)}>{fresh ? "J'ai déjà un compte" : "Je n'ai pas de compte"}</button>
      </form>
    </Dialog>
  );
}

interface Profile { id: number; name: string; guest: boolean; online: boolean; ratings: Record<string, Rating | null>; since: number; record: { won: number; drawn: number; lost: number }; history: { pace: string; at: number; rating: number }[] }
interface Played { id: string; white: string; black: string; whiteRating: number | null; blackRating: number | null; side: Side | null; gain: number | null; status: string; reason: string | null; plies: number; minutes: number | null; increment: number | null; pace: string | null; rated: boolean; level: number | null; opening: string | null; imported: boolean; analysed: boolean; at: number }
export function ProfilePage({ name }: { name: string }) {
  useTitle(name);
  const { me } = useSession(), path = `/players/${encodeURIComponent(name)}`;
  return (
    <main className="page profile">
      <Loaded from={useData<Profile>(path)}>{(p) => {
        const n = p.record.won + p.record.drawn + p.record.lost;
        return <>
          <header><h1>{p.name}</h1><p className="muted">{p.online ? "En ligne" : "Hors ligne"}, au club depuis le {new Date(p.since).toLocaleDateString("fr-FR", { day: "numeric", month: "long", year: "numeric" })}.{n > 0 && ` ${plural(n, "partie")} : ${p.record.won} gagnées, ${p.record.drawn} nulles, ${p.record.lost} perdues.`}</p></header>
          <Curve profile={p} />
          <section aria-labelledby="games"><div className="title"><h2 id="games">Parties</h2><a className="button" href={`/api${path}/pgn`} download><Icon name="down" />Tout télécharger</a></div><Games path={path} own={p.id === me?.id} /></section>
        </>;
      }}</Loaded>
    </main>
  );
}
function Curve({ profile }: { profile: Profile }) {
  const most = Object.keys(PACES).sort((a, b) => (profile.ratings[b]?.games ?? 0) - (profile.ratings[a]?.games ?? 0))[0]!;
  const [pace, setPace] = useState(most), [over, setOver] = useState<number | null>(null);
  const points = profile.history.filter((h) => h.pace === pace);
  const low = Math.floor((Math.min(...points.map((p) => p.rating)) - 25) / 50) * 50, high = Math.ceil((Math.max(...points.map((p) => p.rating)) + 25) / 50) * 50;
  const from = points[0]?.at ?? 0, span = (points.at(-1)?.at ?? 1) - from || 1;
  const x = (i: number) => ((points[i]!.at - from) / span) * 1000, y = (r: number) => 100 - ((r - low) / (high - low)) * 100;
  const d = points.map((p, i) => `${i ? "L" : "M"}${x(i).toFixed(1)} ${y(p.rating).toFixed(1)}`).join(""), shown = points[over ?? points.length - 1];
  const near = (e: React.PointerEvent) => { const r = e.currentTarget.getBoundingClientRect(), t = ((e.clientX - r.left) / r.width) * 1000; let b = 0; points.forEach((_, i) => { if (Math.abs(x(i) - t) < Math.abs(x(b) - t)) b = i; }); setOver(b); };
  return (
    <section className="curve" aria-label="Classement">
      <div className="paces" role="group" aria-label="Cadence">{Object.entries(PACES).map(([k, label]) => { const r = profile.ratings[k]; return <button key={k} aria-pressed={k === pace} onClick={() => { setPace(k); setOver(null); }}><span>{label}</span><b>{r ? r.rating : "—"}{r?.uncertain && <abbr title="Encore incertain">?</abbr>}</b><small>{r ? plural(r.games, "partie") : "pas encore jouée"}</small></button>; })}</div>
      {points.length > 1 ? <figure><figcaption>{shown!.rating} <span>le {day(shown!.at)}</span></figcaption><div className="plot" onPointerMove={near} onPointerLeave={() => setOver(null)}><span className="scale"><i>{high}</i><i>{low}</i></span><svg viewBox="0 0 1000 100" preserveAspectRatio="none" role="img" aria-label={`De ${points[0]!.rating} à ${points.at(-1)!.rating} en ${plural(points.length, "partie")}`}><path className="grid" d="M0 0H1000M0 50H1000M0 100H1000" /><path className="line" d={d} /></svg><i className="point" style={{ left: `${x(over ?? points.length - 1) / 10}%`, top: `${y(shown!.rating)}%` }} /></div></figure> : <p className="muted">La courbe apparaît à la deuxième partie classée.</p>}
    </section>
  );
}
function Games({ path, own }: { path: string; own: boolean }) {
  const [list, setList] = useState<{ games: Played[]; next: number | null }>();
  const { busy, error, run } = useAction();
  const load = (before: number | null) => run(async () => { const r = await call<{ games: Played[]; next: number | null }>("GET", `${path}/games${query({ before })}`); setList((l) => (before === null || !l ? r : { games: [...l.games, ...r.games], next: r.next })); });
  useEffect(() => { void load(null); }, [path]);
  if (!list) return <><ErrorText error={error} />{busy && <p className="muted">Chargement…</p>}</>;
  if (!list.games.length) return <p className="muted">{own ? <>Aucune partie pour l'instant. <a href="/">En jouer une</a></> : "Aucune partie pour l'instant."}</p>;
  return <>
    <ul className="games">{list.games.map((g) => { const won = g.side === g.status ? "won" : g.side && (g.status === "white" || g.status === "black") ? "lost" : "";
      return <li key={g.id}><a href={`/partie/${g.id}`}><b className={`result ${won}`}>{result(g.status)}</b><span className="names"><span><i className="chip white" aria-label="Blancs" role="img" />{g.white} <small>{g.whiteRating}</small></span><span><i className="chip black" aria-label="Noirs" role="img" />{g.black} <small>{g.blackRating}</small></span></span>
        <span className="how">{g.opening ?? "Position libre"}<small>{g.imported ? "Importée" : verdict(g)}, {plural(Math.ceil(g.plies / 2), "coup")}{g.analysed && ", analysée"}</small></span><span className="when">{g.imported ? "" : tempo(g.minutes, g.increment)}<small>{day(g.at)}</small></span><span className={`gain ${g.gain !== null && g.gain < 0 ? "loss" : ""}`}>{g.gain === null ? "" : `${g.gain < 0 ? "−" : "+"}${Math.abs(g.gain)}`}</span></a></li>; })}</ul>
    <ErrorText error={error} />{list.next !== null && <button disabled={busy} onClick={() => void load(list.next)}>Parties plus anciennes</button>}
  </>;
}

export function Leaders() {
  useTitle("Classement");
  const { me } = useSession();
  return (
    <main className="page"><header><h1>Classement</h1><p className="muted">Méthode Glicko-2, à partir de cinq parties classées. Un point d'interrogation : force encore incertaine.</p></header>
      <Loaded from={useData<Record<string, { name: string; rating: number; games: number; uncertain: boolean }[]>>("/leaders")}>{(l) => <div className="leaders">{Object.entries(PACES).map(([k, label]) => <section key={k} aria-labelledby={k}><h2 id={k}>{label}</h2>{l[k]!.length ? <ol>{l[k]!.map((p, i) => <li key={p.name} className={p.name === me?.name ? "me" : ""}><span className="place">{i + 1}</span><a href={`/joueur/${encodeURIComponent(p.name)}`}>{p.name}</a><small>{plural(p.games, "partie")}</small><b>{p.rating}{p.uncertain && <abbr title="Encore incertain">?</abbr>}</b></li>)}</ol> : <p className="muted">Personne n'a encore joué cinq parties classées.</p>}</section>)}</div>}</Loaded>
    </main>
  );
}
