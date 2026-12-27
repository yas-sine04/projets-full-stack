import { type FormEvent, useCallback, useEffect, useState } from "react";
import { Board } from "./Board";
import { type Eval, type Opening, other, PIECES, score, type Side, START, turnOf, typed, written } from "./chess";
import { call, day, ErrorText, go, Loaded, plural, useAction, useData, useLocation, useTitle } from "./lib";
import { member, useSession } from "./session";
import { Icon } from "./ui";

interface Position { fen: string; turn: Side; check: boolean; end: string | null; legal: { uci: string; san: string; fen: string }[]; opening: Opening | null; played: { uci: string; games: number; white: number; draw: number; black: number }[] }
const at = (fen: string) => `/position?fen=${encodeURIComponent(fen)}`;
const ENDS: Record<string, string> = { MATE: "Mat.", STALEMATE: "Pat.", MATERIAL: "Nulle : plus assez de pièces pour mater." };

/** L'échiquier libre : essayer des coups, voir ce qui s'est joué au club, demander l'avis du moteur. */
export function Explore() {
  useTitle("Analyse");
  const { letters, ensure, me, signIn } = useSession();
  const wanted = useLocation().searchParams.get("fen") ?? START;
  const [line, setLine] = useState<{ start: string; moves: { uci: string; san: string; fen: string }[]; at: number }>({ start: wanted, moves: [], at: 0 });
  const [view, setView] = useState<Side>(() => turnOf(wanted));
  useEffect(() => { setLine((l) => (l.start === wanted ? l : { start: wanted, moves: [], at: 0 })); }, [wanted]);
  const fen = line.at ? line.moves[line.at - 1]!.fen : line.start;
  const from = useData<Position>(at(fen)), [shown, setShown] = useState<Position>();
  useEffect(() => { if (from.data) setShown(from.data); }, [from.data]);
  const p = from.data ?? (shown?.fen === fen ? shown : undefined);
  const [advice, setAdvice] = useState<{ fen: string; e: Eval & { depth?: number } }>();
  const [opinion, setOpinion] = useState(false);
  const judging = useAction(), bringing = useAction();
  const { run } = judging;
  useEffect(() => {
    if (!opinion || advice?.fen === fen) return;
    let gone = false;
    const t = setTimeout(() => void run(async () => { await ensure(); const e = await call<Eval>("POST", "/judge", { fen }); if (!gone) setAdvice({ fen, e }); }), 250);
    return () => { gone = true; clearTimeout(t); };
  }, [opinion, fen, advice?.fen, run, ensure]);
  const e = opinion && advice?.fen === fen ? advice.e : undefined;
  const play = useCallback((uci: string) => {
    const m = p?.legal.find((x) => x.uci === uci);
    if (m) setLine((l) => (l.moves[l.at]?.uci === uci ? { ...l, at: l.at + 1 } : { ...l, moves: [...l.moves.slice(0, l.at), m], at: l.at + 1 }));
  }, [p]);
  const jump = (n: number) => setLine((l) => ({ ...l, at: Math.max(0, Math.min(l.moves.length, n)) }));
  useEffect(() => {
    const key = (k: KeyboardEvent) => { if ((k.target as Element).closest?.("input, textarea") || k.ctrlKey || k.metaKey || k.altKey) return; if (k.key === "ArrowLeft") { k.preventDefault(); jump(line.at - 1); } if (k.key === "ArrowRight") { k.preventDefault(); jump(line.at + 1); } };
    addEventListener("keydown", key);
    return () => removeEventListener("keydown", key);
  }, [line.at]);
  const setUp = (f: FormEvent<HTMLFormElement>) => { f.preventDefault(); go(`/analyse?fen=${encodeURIComponent(String(new FormData(f.currentTarget).get("fen")).trim() || START)}`); };
  const bring = (f: FormEvent<HTMLFormElement>) => { f.preventDefault(); const d = new FormData(f.currentTarget); void bringing.run(async () => go(`/partie/${(await call<{ game: string }>("POST", "/games", { pgn: d.get("pgn"), side: d.get("side") })).game}`)); };
  const total = p?.played.reduce((n, m) => n + m.games, 0) ?? 0, black = turnOf(line.start) === "black";
  return (
    <main className="game study">
      <h1 className="hidden">Analyse</h1>
      <div className="table"><Board fen={fen} view={view} last={line.moves[line.at - 1]?.uci} check={p?.check} legal={p?.legal.map((m) => m.uci) ?? []} play={play} arrow={e?.best} />{from.error ? <ErrorText error={from.error} /> : null}</div>
      <div className="side">
        <p className="facts"><b>{p?.opening?.name ?? (line.start === START && line.at === 0 ? "Position de départ" : "Position libre")}</b>{p?.end ? <span>{ENDS[p.end] ?? "Partie finie."}</span> : <span>trait aux {turnOf(fen) === "white" ? "blancs" : "noirs"}</span>}</p>
        {line.moves.length > 0 && <p className="line">{line.moves.map((m, i) => { const n = i + (black ? 1 : 0); return <span key={i}>{(n % 2 === 0 || i === 0) && <i>{Math.floor(n / 2) + 1}{n % 2 ? "…" : "."}</i>}<button aria-current={line.at === i + 1 || undefined} onClick={() => jump(i + 1)}>{written(m.san, letters)}</button></span>; })}</p>}
        <nav className="replay" aria-label="Parcourir la ligne">
          <button aria-label="Début" disabled={!line.at} onClick={() => jump(0)}><Icon name="first" /></button><button aria-label="Coup précédent" disabled={!line.at} onClick={() => jump(line.at - 1)}><Icon name="back" /></button>
          <button aria-label="Coup suivant" disabled={line.at === line.moves.length} onClick={() => jump(line.at + 1)}><Icon name="next" /></button><button aria-label="Fin" disabled={line.at === line.moves.length} onClick={() => jump(line.moves.length)}><Icon name="last" /></button>
          <button aria-label="Retourner l'échiquier" onClick={() => setView(other(view))}><Icon name="flip" /></button>
        </nav>
        <section className="advice"><label className="check"><input type="checkbox" checked={opinion} onChange={(x) => setOpinion(x.target.checked)} />Avis du moteur</label>
          {opinion && <p className="insight" aria-live="polite">{e ? e.line.length ? <><b className="score">{score(e)}</b><span>{written(e.line.join(" "), letters)} <small className="muted">profondeur {e.depth}</small></span></> : <span>La partie est finie.</span> : judging.error ? null : <span className="muted">Le moteur réfléchit…</span>}</p>}
          <ErrorText error={opinion ? judging.error : null} /></section>
        <section><h2>Joué au club</h2>
          {total ? <table className="played"><thead><tr><th scope="col">Coup</th><th scope="col">Parties</th><th scope="col">Blancs, nulles, noirs</th></tr></thead><tbody>{p!.played.map((m) => { const san = p!.legal.find((x) => x.uci === m.uci)?.san ?? m.uci, pc = (n: number) => Math.round((n / m.games) * 100); return <tr key={m.uci}><td><button onClick={() => play(m.uci)}>{written(san, letters)}</button></td><td>{m.games}</td><td><span className="share" role="img" aria-label={`${pc(m.white)} % pour les blancs, ${pc(m.draw)} % de nulles, ${pc(m.black)} % pour les noirs`}><i style={{ flexGrow: m.white }} /><i style={{ flexGrow: m.draw }} /><i style={{ flexGrow: m.black }} /></span></td></tr>; })}</tbody></table> : <p className="muted">Personne n'est encore passé par ici.</p>}</section>
        <div className="row"><a className="button" href={`/?fen=${encodeURIComponent(fen)}`}>Jouer cette position</a></div>
        <details><summary>Partir d'une autre position</summary><form className="form" onSubmit={setUp}><label>Position (FEN)<input name="fen" key={fen} defaultValue={fen} spellCheck={false} /></label><button>Installer</button></form></details>
        <details><summary>Importer une partie</summary>{member(me) ? <form className="form" onSubmit={bring}><label>Texte de la partie (PGN)<textarea name="pgn" rows={6} required spellCheck={false} placeholder="1. e4 e5 2. Nf3 …" /></label><label>J'y jouais<select name="side"><option value="">Ni les blancs ni les noirs</option><option value="white">Les blancs</option><option value="black">Les noirs</option></select></label><ErrorText error={bringing.error} /><button className="primary" disabled={bringing.busy}>Importer</button></form> : <p className="muted">Il faut un compte pour garder une partie. <button className="link" onClick={signIn}>Se connecter</button></p>}</details>
      </div>
    </main>
  );
}

interface Exercise { id: number; game: string; ply: number; fen: string; played: string; turn: Side; check: boolean; white: string; black: string; day: number; streak: number }
interface Next { due: number; total: number; known: number; next: number | null; exercise: Exercise | null }
export function Exercises() {
  useTitle("Exercices");
  const { me, signIn } = useSession();
  const from = useData<Next>(member(me) ? "/exercises" : null);
  if (!member(me)) return <main className="alone"><h1>Vos erreurs, vos exercices</h1><p>Chaque erreur trouvée en analysant vos parties devient un exercice. Il revient jusqu'à ce que le bon coup soit devenu un réflexe.</p><button className="primary" onClick={signIn}>Se connecter</button></main>;
  return <Loaded from={from}>{(n) => n.exercise ? <Solve key={n.exercise.id} e={n.exercise} counts={n} next={from.reload} /> : (
    <main className="alone"><h1>{n.total ? "C'est tout pour aujourd'hui" : "Pas encore d'exercice"}</h1>
      <p>{n.total ? `${plural(n.total, "exercice")} en réserve, dont ${n.known} ${n.known > 1 ? "acquis" : "acquis"}. ${n.next ? `Le prochain revient le ${new Date(n.next).toLocaleString("fr-FR", { day: "numeric", month: "long", hour: "2-digit", minute: "2-digit" })}.` : ""}` : "Jouez une partie, puis demandez son analyse : vos erreurs apparaîtront ici."}</p>
      <a className="button primary" href={n.total ? "/" : `/joueur/${encodeURIComponent(me!.name)}`}>{n.total ? "Jouer une partie" : "Voir mes parties"}</a></main>
  )}</Loaded>;
}
function Solve({ e, counts, next }: { e: Exercise; counts: Next; next: () => Promise<void> }) {
  const { letters } = useSession();
  const { data } = useData<Position>(at(e.fen));
  const [tried, setTried] = useState<{ uci: string; san: string; fen: string } | null>(null);
  const [answer, setAnswer] = useState<{ right: boolean; best: string; line: string[]; days: number; seen: boolean } | null>(null);
  const [wrong, setWrong] = useState<string[]>([]), [text, setText] = useState("");
  const { busy, error, run } = useAction();
  const done = answer && (answer.right || answer.seen);
  const send = (uci: string | null) => {
    const m = data?.legal.find((x) => x.uci === uci) ?? null;
    if (busy || done || (uci && !m)) return;
    setTried(m);
    void run(async () => {
      const a = await call<{ right: boolean; best: string; line: string[]; days: number }>("POST", `/exercises/${e.id}`, { move: uci });
      setAnswer({ ...a, seen: uci === null });
      if (!a.right && m) setWrong((w) => [...w, m.san]);
    }).then((ok) => { if (!ok) setTried(null); });
  };
  const best = data?.legal.find((x) => x.uci === answer?.best);
  return (
    <main className="game study">
      <h1 className="hidden">Exercices</h1>
      <div className="table"><Board fen={tried && (busy || done || answer) ? tried.fen : e.fen} view={e.turn} last={tried?.uci} check={!tried && e.check} legal={tried || done ? [] : data?.legal.map((m) => m.uci) ?? []} play={send} arrow={answer?.seen ? answer.best : null} /></div>
      <div className="side">
        <p className="facts"><b>{plural(counts.due, "exercice")} à faire</b><span>{counts.known} acquis sur {counts.total}</span></p>
        <p className="ask">{e.white} contre {e.black} ({day(e.day)}). Ici, vous avez joué <s>{written(e.played, letters)}</s>. {e.turn === "white" ? "Les blancs" : "Les noirs"} ont bien mieux.</p>
        <div className="answer" aria-live="polite">
          {busy && <p className="muted">Vérification…</p>}
          {!busy && answer?.right && <p className="good"><b>Bien vu, {written(tried!.san, letters)} !</b> {tried!.uci === answer.best ? "" : "Le moteur aurait choisi un autre coup, presque équivalent. "}Suite : {written(answer.line.join(" "), letters)}. {answer.days > 1 ? `Il reviendra dans ${answer.days} jours.` : "Il reviendra demain."}</p>}
          {!busy && answer && !answer.right && !answer.seen && <p className="bad"><b>{written(tried?.san ?? wrong.at(-1) ?? "", letters)} n'est pas le coup.</b> Cherchez encore, ou regardez la solution.</p>}
          {!busy && answer?.seen && <p><b>Il fallait {best ? written(best.san, letters) : answer.best}</b>, un coup de {best ? PIECES[pieceOf(best.san)] : "pièce"}. Suite : {written(answer.line.join(" "), letters)}. Il revient dans dix minutes.</p>}
        </div>
        <ErrorText error={error} />
        <div className="row">{done ? <button className="primary" onClick={() => void next()} autoFocus>Suivant</button> : <>{answer && tried && <button className="primary" onClick={() => { setTried(null); setAnswer(null); }}>Réessayer</button>}<button disabled={busy} onClick={() => send(null)}>Voir la solution</button></>}<a className="button" href={`/partie/${e.game}`}>Revoir la partie</a></div>
        {!done && !tried && <form className="typed" onSubmit={(x) => { x.preventDefault(); const u = typed(text, e.fen, data?.legal.map((m) => m.uci) ?? [], letters); if (u) { send(u); setText(""); } }}><label htmlFor="typed">Coup au clavier</label><input id="typed" value={text} autoComplete="off" spellCheck={false} placeholder={letters === "fr" ? "Cf3" : "Nf3"} onChange={(x) => setText(x.target.value)} /><button disabled={!text}>Jouer</button></form>}
      </div>
    </main>
  );
}
const pieceOf = (san: string) => (/^[KQRBN]/.test(san) ? san[0]!.toLowerCase() : san.startsWith("O") ? "k" : "p");
