import { type FormEvent, useCallback, useEffect, useRef, useState } from "react";
import { Mini } from "./Board";
import { PACES, tempo } from "./chess";
import { ApiError, call, ErrorText, go, Loaded, plural, useAction, useData, useLive, useLocation, useTitle } from "./lib";
import { member, type Rating, useSession } from "./session";
import { Choice, Dialog } from "./ui";

interface Seek { id: number; player: string; playerId: number; guest: boolean; rating: number | null; minutes: number; increment: number; pace: string; rated: boolean; color: string }
interface Card { id: string; white: string; black: string; whiteId: number | null; blackId: number | null; whiteRating: number | null; blackRating: number | null; minutes: number | null; increment: number | null; fen: string; last: string; yours?: boolean }
interface Lobby { seeks: Seek[]; watch: Card[]; mine: Card[]; online: number }
const QUICK: [number, number][] = [[1, 0], [2, 1], [3, 0], [3, 2], [5, 0], [5, 3], [10, 0], [10, 5], [15, 10]];
const pace = (m: number, i: number) => { const s = m * 60 + 40 * i; return s < 180 ? "bullet" : s < 480 ? "blitz" : "rapide"; };

export function Home() {
  useTitle("");
  const { me, ratings, ensure } = useSession();
  const { data, error: broken, reload } = useData<Lobby>("/lobby");
  const [lobby, setLobby] = useState<Lobby>();
  const asked = useLocation().searchParams.get("fen");
  const [custom, setCustom] = useState<null | { fen?: string }>(asked ? { fen: asked } : null);
  const { busy, error, run } = useAction();
  useEffect(() => { if (data) setLobby(data); }, [data]);
  useEffect(() => { void reload(); }, [me?.id, reload]);
  const later = useRef(0);
  useLive("lobby", (m) => {
    if (m.type === "watching" && m.topic === "lobby") void reload();
    if (m.type === "seeks") setLobby((l) => l && { ...l, seeks: m.seeks });
    if (m.type === "board") {
      setLobby((l) => l && { ...l, watch: l.watch.map((g) => (g.id === m.game ? { ...g, fen: m.fen, last: m.last } : g)), mine: l.mine.map((g) => (g.id === m.game ? { ...g, fen: m.fen, last: m.last } : g)) });
      if (lobby && !lobby.watch.some((g) => g.id === m.game) && !later.current) later.current = window.setTimeout(() => { later.current = 0; void reload(); }, 3000);
    }
    if (m.type === "ended") { clearTimeout(later.current); later.current = window.setTimeout(() => { later.current = 0; void reload(); }, 600); }
  });
  useEffect(() => () => clearTimeout(later.current), []);
  const mine = lobby?.seeks.find((s) => s.playerId === me?.id);
  const seek = (minutes: number, increment: number) => void run(async () => {
    if (mine && mine.minutes === minutes && mine.increment === increment) { await call("DELETE", "/seeks"); return; }
    const p = await ensure();
    await call("POST", "/seeks", { minutes, increment, rated: !p.guest, color: "any" });
  });
  const close = () => { setCustom(null); if (asked) go("/", true); };
  return (
    <main className="home page">
      <header className="lead"><h1>{member(me) ? `À vous de jouer, ${me!.name}` : "Une partie, là, maintenant ?"}</h1><p>{member(me) ? "Choisissez une cadence : le premier membre de votre force qui choisit la même s'assied en face." : "Choisissez une cadence. Pas besoin de compte pour jouer ; il en faut un pour être classé et garder ses exercices."}</p></header>
      {lobby && lobby.mine.length > 0 && <section className="mine" aria-label="Vos parties en cours">{lobby.mine.map((g) => <a key={g.id} href={`/partie/${g.id}`} className={g.yours ? "yours" : ""}><Mini fen={g.fen} last={g.last} view={g.blackId === me?.id ? "black" : "white"} /><span><b>{g.blackId === me?.id ? g.white : g.black}</b>{tempo(g.minutes, g.increment)}<em>Reprendre la partie</em></span></a>)}</section>}
      <section aria-labelledby="quick" className="quick">
        <h2 id="quick">Cadences</h2>
        <div className="tempos">{QUICK.map(([m, i]) => { const on = mine?.minutes === m && mine.increment === i, n = lobby?.seeks.filter((s) => s.minutes === m && s.increment === i && s.playerId !== me?.id).length ?? 0; return <button key={`${m}+${i}`} aria-pressed={on} disabled={busy} onClick={() => seek(m, i)}><b>{m}<i>+</i>{i}</b><span>{on ? "On cherche…" : n ? `${plural(n, "joueur")} en attente` : PACES[pace(m, i)]}</span></button>; })}</div>
        <ErrorText error={error} />
        <div className="row big"><button className="primary" onClick={() => setCustom({})}>Contre l'ordinateur</button><button onClick={() => setCustom({ fen: "" })}>Défier un ami, ou régler sa partie</button></div>
      </section>
      <section aria-labelledby="waiting" className="waiting">
        <h2 id="waiting">En attente</h2>
        <Loaded from={{ data: lobby, error: broken }}>{(l) => l.seeks.length ? <ul>{l.seeks.map((s) => <li key={s.id}><button disabled={busy || (s.rated && !member(me) && s.playerId !== me?.id)} title={s.rated && !member(me) ? "Partie classée : il faut un compte" : undefined} onClick={() => void run(async () => { if (s.playerId === me?.id) { await call("DELETE", "/seeks"); return; } await ensure(); await call("POST", `/seeks/${s.id}/join`); })}><b>{tempo(s.minutes, s.increment)}</b><span>{s.playerId === me?.id ? "Vous" : s.player}{s.rating !== null && <small> {s.rating}</small>}</span><em>{s.playerId === me?.id ? "Retirer" : s.rated ? "Classée" : "Amicale"}</em></button></li>)}</ul> : <p className="muted">Personne n'attend. Prenez une cadence : vous serez le premier de la liste.</p>}</Loaded>
        {member(me) && ratings && <dl className="levels">{Object.entries(PACES).map(([k, label]) => { const r = ratings[k] as Rating | null; return <div key={k}><dt>{label}</dt><dd>{r ? <>{r.rating}{r.uncertain && <abbr title="Encore incertain : jouez quelques parties de plus">?</abbr>}</> : "—"}</dd></div>; })}</dl>}
      </section>
      <section aria-labelledby="watch" className="watch">
        <h2 id="watch">À regarder</h2>
        {lobby?.watch.length ? <ul>{lobby.watch.map((g) => <li key={g.id}><a href={`/partie/${g.id}`}><Mini fen={g.fen} last={g.last} /><span className="names"><span>{g.white} <small>{g.whiteRating}</small></span><span>{g.black} <small>{g.blackRating}</small></span></span></a></li>)}</ul> : <p className="muted">Aucune partie en cours. La prochaine sera peut-être la vôtre.</p>}
      </section>
      {custom && <NewGame friend={custom.fen === ""} fen={custom.fen || undefined} close={close} />}
    </main>
  );
}

const LEVELS = ["Découvre le jeu", "Oublie ses pièces", "Voit les prises", "Voit les menaces", "Joueur de club", "Bon joueur de club", "Joueur de compétition", "Pleine force"];
function NewGame({ friend, fen, close }: { friend: boolean; fen?: string; close: () => void }) {
  const { me, ensure } = useSession();
  const [against, setAgainst] = useState<"computer" | "friend" | "open">(friend ? "friend" : "computer");
  const [level, setLevel] = useState(3), [timed, setTimed] = useState(friend ? 1 : 0), [minutes, setMinutes] = useState(10), [increment, setIncrement] = useState(5);
  const [color, setColor] = useState<"any" | "white" | "black">("any"), [rated, setRated] = useState(0);
  const { busy, error, run } = useAction();
  const clocked = timed === 1 || against === "open";
  const submit = (e: FormEvent) => {
    e.preventDefault();
    void run(async () => {
      await ensure();
      const setting = { minutes: clocked ? minutes : null, increment: clocked ? increment : null, color, rated: rated === 1 && clocked && against !== "computer" };
      if (against === "computer") go(`/partie/${(await call<{ game: string }>("POST", "/computer", { ...setting, level, fen })).game}`);
      else if (against === "friend") go(`/defi/${(await call<{ id: string }>("POST", "/challenges", setting)).id}`);
      else { await call("POST", "/seeks", setting); close(); }
    });
  };
  return (
    <Dialog title={fen ? "Jouer cette position" : "Nouvelle partie"} close={close}>
      <form onSubmit={submit} className="form">
        {!fen && <Choice label="Adversaire" value={against} options={[["computer", "L'ordinateur"], ["friend", "Un ami"], ["open", "Le premier venu"]]} change={setAgainst} />}
        {against === "computer" && <label className="slider">Niveau {level} <span className="muted">{LEVELS[level - 1]}</span><input type="range" min={1} max={8} value={level} aria-valuetext={`Niveau ${level}, ${LEVELS[level - 1]}`} onChange={(e) => setLevel(+e.target.value)} /></label>}
        {against !== "open" && <Choice label="Pendule" value={timed} options={[[0, "Sans pendule"], [1, "Avec pendule"]]} change={setTimed} />}
        {clocked && <div className="pair"><label>Minutes<input type="number" min={0.25} max={180} step={0.25} required value={minutes} onChange={(e) => setMinutes(e.target.valueAsNumber)} /></label><label>Secondes par coup<input type="number" min={0} max={180} required value={increment} onChange={(e) => setIncrement(e.target.valueAsNumber)} /></label></div>}
        <Choice label="Votre couleur" value={color} options={[["white", "Blancs"], ["any", "Au hasard"], ["black", "Noirs"]]} change={setColor} />
        {against !== "computer" && clocked && member(me) && <Choice label="Enjeu" value={rated} options={[[0, "Amicale"], [1, "Classée"]]} change={setRated} />}
        <ErrorText error={error} />
        <button className="primary" disabled={busy}>{against === "friend" ? "Obtenir le lien" : against === "open" ? "Chercher" : "Commencer"}</button>
      </form>
    </Dialog>
  );
}

interface Challenge { id: string; player: string; playerId: number; minutes: number | null; increment: number | null; rated: boolean; color: string; game: string | null }
export function ChallengePage({ id }: { id: string }) {
  useTitle("Défi");
  const { me, ensure, signIn } = useSession();
  const from = useData<Challenge>(`/challenges/${id}`);
  const { busy, error, run } = useAction();
  const [copied, setCopied] = useState(false);
  const { reload } = from;
  useLive(null, useCallback((m: { type: string }) => { if (m.type === "hello") void reload(); }, [reload]));
  return (
    <main className="alone">
      <Loaded from={from}>{(c) => {
        const own = c.playerId === me?.id, what = `${tempo(c.minutes, c.increment)}, ${c.rated ? "classée" : "amicale"}`, link = `${location.origin}/defi/${c.id}`;
        const color = c.color === "any" ? "couleurs au hasard" : own === (c.color === "white") ? "vous avez les blancs" : "vous avez les noirs";
        if (c.game) return <><h1>Défi relevé</h1><a className="button primary" href={`/partie/${c.game}`}>Voir la partie</a></>;
        if (own) return <><h1>Votre défi est prêt</h1><p>{what}, {color}. Envoyez ce lien ; la partie commence dès qu'il est ouvert et accepté. Gardez cette page ouverte.</p>
          <div className="copy"><input readOnly value={link} aria-label="Lien du défi" onFocus={(e) => e.target.select()} /><button className="primary" onClick={() => void navigator.clipboard.writeText(link).then(() => setCopied(true), () => {})}>{copied ? "Copié" : "Copier"}</button></div>
          <button disabled={busy} onClick={() => void run(async () => { await call("DELETE", `/challenges/${c.id}`); go("/"); })}>Retirer le défi</button><ErrorText error={error} /></>;
        return <><h1>{c.player} vous défie</h1><p>{what}, {color}.</p>
          {c.rated && !member(me) ? <button className="primary" onClick={signIn}>Se connecter pour relever le défi</button> : <button className="primary" disabled={busy} onClick={() => void run(async () => { await ensure(); go(`/partie/${(await call<{ game: string }>("POST", `/challenges/${c.id}/accept`)).game}`); })}>Relever le défi</button>}<ErrorText error={error} /></>;
      }}</Loaded>
      {from.error instanceof ApiError && from.error.status === 404 && <a href="/">Retour au salon</a>}
    </main>
  );
}
