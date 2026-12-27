import { useCallback, useEffect, useRef, useState } from "react";
import { Board } from "./Board";
import { type Analysis, balance, chances, type Eval, type Game, type GameState, JUDGMENTS, type Judgment, type Letters, type Move, other, PACES, RESULTS, score, type Side, tempo, turnOf, typed, verdict, written } from "./chess";
import { Digits, DoubleClock, useLeft } from "./Clock";
import { call, ErrorText, go, useAction, useLive, useTitle } from "./lib";
import { Piece } from "./Pieces";
import { member, useSession } from "./session";
import { Icon } from "./ui";

// Le bruit d'une pièce posée, sans fichier.
let audio: AudioContext | null = null;
export const muted = { value: localStorage.getItem("roque.muet") === "oui" };
function tock(take: boolean) {
  if (muted.value) return;
  try {
    audio ??= new AudioContext();
    if (audio.state !== "running") return;
    const t = audio.currentTime, o = audio.createOscillator(), g = audio.createGain();
    o.type = "triangle"; o.frequency.setValueAtTime(take ? 240 : 170, t); o.frequency.exponentialRampToValueAtTime(70, t + 0.06);
    g.gain.setValueAtTime(0.35, t); g.gain.exponentialRampToValueAtTime(0.001, t + 0.09);
    o.connect(g).connect(audio.destination); o.start(t); o.stop(t + 0.1);
  } catch { /* pas de son sur cet appareil */ }
}

export function GamePage({ id }: { id: string }) {
  const [game, setGame] = useState<Game>();
  const [received, setReceived] = useState(0);
  const [error, setError] = useState<unknown>();
  const [progress, setProgress] = useState<{ done: number; total: number }>();
  const latest = useRef<Game>(undefined);
  latest.current = game;
  const show = useCallback((g: Game) => { latest.current = g; setGame(g); setReceived(performance.now()); }, []);
  // Une réponse peut être déjà périmée quand elle arrive : la dernière demande l'emporte, et on relit si du nouveau est venu entre-temps.
  const asked = useRef(0), heard = useRef(0);
  const load = useCallback(async () => {
    const mine = ++asked.current;
    try {
      let g: Game, before: number;
      do { before = heard.current; g = await call<Game>("GET", `/games/${id}`); } while (mine === asked.current && before !== heard.current);
      if (mine === asked.current) { setError(undefined); show(g); }
    } catch (e) { if (mine === asked.current) setError(e); }
  }, [id, show]);
  useEffect(() => { void load(); }, [load]);
  useLive(`game:${id}`, (m) => {
    if (m.type === "watching" && m.topic === `game:${id}`) void load();
    if (m.game === id && m.type === "analysing") setProgress({ done: m.done, total: m.total });
    if (m.game === id && m.type === "analysed") { setProgress(undefined); void load(); }
    if (m.type !== "game" || m.game.id !== id) return;
    heard.current++;
    const g = m.game as GameState, was = latest.current, last = m.last as Move | null;
    if (!was) return;
    // Un message suffit pour suivre ; s'il en manque un, on relit tout.
    const moves = g.count === was.moves.length && last?.fen === was.moves.at(-1)?.fen ? was.moves : g.count === was.moves.length + 1 && last ? [...was.moves, last] : null;
    if (!moves) { void load(); return; }
    if (moves !== was.moves) tock(last!.san.includes("x"));
    show({ ...was, ...g, moves });
  });
  if (!game) return <main className="page"><h1 className="hidden">Partie</h1>{error ? <ErrorText error={error} /> : <p role="status" className="muted">Installation de l'échiquier…</p>}</main>;
  return <Table key={game.id} game={game} received={received} reload={load} progress={progress} problem={error} />;
}

function Table({ game, received, reload, progress, problem }: { game: Game; received: number; reload: () => Promise<void>; progress?: { done: number; total: number }; problem: unknown }) {
  const { me, letters } = useSession();
  const side: Side | null = game.owner === null && me ? (game.white.id === me.id ? "white" : game.black.id === me.id ? "black" : null) : me && game.black.id === me.id ? "black" : me && game.white.id === me.id ? "white" : null;
  const playing = game.status === "playing", seated = game.owner === null ? side : null;
  const [turned, setTurned] = useState(false);
  const view = turned ? other(side ?? "white") : side ?? "white";
  const [at, setAt] = useState<number | null>(playing ? null : game.moves.length);
  const ply = at === null ? game.moves.length : Math.min(at, game.moves.length), live = ply === game.moves.length;
  const left = useLeft(game, received);
  const { busy, error, run } = useAction();
  const [planned, setPlanned] = useState<string | null>(null);
  const [sent, setSent] = useState<{ ply: number; uci: string } | null>(null);
  const [best, setBest] = useState(true);
  useTitle(`${game.white.name} – ${game.black.name}`);
  const pendingFen = sent && sent.ply === game.moves.length ? sent : null;
  const fen = ply === 0 ? game.start : game.moves[ply - 1]!.fen;
  const mine = playing && seated !== null && game.turn === seated && live && !pendingFen;

  const jump = useCallback((n: number) => setAt(() => (n >= game.moves.length ? (playing ? null : game.moves.length) : Math.max(0, n))), [game.moves.length, playing]);
  useEffect(() => {
    const key = (e: globalThis.KeyboardEvent) => {
      if ((e.target as Element).closest?.("input, textarea, select, dialog, fieldset") || e.ctrlKey || e.metaKey || e.altKey) return;
      const to = ({ ArrowLeft: ply - 1, ArrowRight: ply + 1, Home: 0, End: game.moves.length } as Record<string, number>)[e.key];
      if (to !== undefined) { e.preventDefault(); jump(to); }
    };
    addEventListener("keydown", key);
    return () => removeEventListener("keydown", key);
  }, [ply, jump, game.moves.length]);

  const play = useCallback((uci: string) => {
    const n = game.moves.length;
    setSent({ ply: n, uci });
    void run(async () => {
      try { await call("POST", `/games/${game.id}/moves`, { ply: n, uci }); }
      catch (e) { setSent(null); void reload(); throw e; }
    });
  }, [game.id, game.moves.length, reload, run]);
  // Le coup préparé part dès que l'autre a joué, s'il est encore permis.
  useEffect(() => {
    if (!planned || !playing || game.turn !== seated) return;
    const found = game.legal.find((u) => u.startsWith(planned));
    setPlanned(null);
    if (found) play(found.length > 4 ? `${planned}q` : found);
  }, [planned, playing, game.turn, game.legal, seated, play]);
  // La revanche acceptée emmène les deux joueurs, et qui regardait encore.
  const again = useRef(game.rematch);
  useEffect(() => { if (game.rematch && !again.current && seated) go(`/partie/${game.rematch}`); }, [game.rematch, seated]);

  const evals = game.analysis?.evals, here = evals?.[ply];
  const seat = (s: Side) => <Strip key={s} game={game} side={s} left={left[s]} fen={fen} playing={playing} />;
  return (
    <main className="game">
      <h1 className="hidden">Partie entre {game.white.name} et {game.black.name}</h1>
      <div className="table">
        {seat(other(view))}
        <div className="with-bar">
          {evals && <Bar e={here} view={view} />}
          <Board fen={fen} view={view} last={game.moves[ply - 1]?.uci} check={live ? game.check : game.moves[ply - 1]?.san.match(/[+#]/) !== null && ply > 0} legal={mine ? game.legal : []} play={mine ? play : undefined}
            ahead={playing && seated && live && !mine && !pendingFen ? seated : undefined} planned={planned ?? pendingFen?.uci} plan={setPlanned} arrow={best && here?.best ? here.best : null} />
        </div>
        {seat(view)}
      </div>
      <div className="side">
        {game.minutes !== null && <DoubleClock left={left} turn={game.turn} running={game.running} bottom={view} status={game.status} reason={game.reason} />}
        <p className="facts"><b>{game.owner !== null ? "Partie importée" : `${tempo(game.minutes, game.increment)}${game.pace ? ` ${PACES[game.pace]!.toLowerCase()}` : ""}`}</b>{game.owner === null && <span>{game.rated ? "classée" : "amicale"}</span>}{game.opening && <span title={game.opening.eco}>{game.opening.name}</span>}</p>
        <p className={`status${playing ? "" : " done"}`} role="status">{playing ? (seated ? (game.turn === seated ? (game.minutes !== null && game.moves.length < 2 ? "À vous de jouer. Sans premier coup d'ici une minute, la partie est annulée." : "À vous de jouer.") : "À l'adversaire de jouer.") : `Trait aux ${game.turn === "white" ? "blancs" : "noirs"}.`) : `${verdict(game)}.`}</p>
        <Moves game={game} ply={ply} jump={jump} letters={letters} />
        <nav className="replay" aria-label="Parcourir la partie">
          <button aria-label="Début" disabled={ply === 0} onClick={() => jump(0)}><Icon name="first" /></button><button aria-label="Coup précédent" disabled={ply === 0} onClick={() => jump(ply - 1)}><Icon name="back" /></button>
          <button aria-label="Coup suivant" disabled={live} onClick={() => jump(ply + 1)}><Icon name="next" /></button><button aria-label="Fin" disabled={live} onClick={() => jump(game.moves.length)}><Icon name="last" /></button>
          <button aria-label="Retourner l'échiquier" onClick={() => setTurned(!turned)}><Icon name="flip" /></button><Mute />
        </nav>
        <ErrorText error={error ?? problem} />
        {playing && seated && <Actions game={game} side={seated} busy={busy} run={run} play={mine ? play : undefined} letters={letters} fen={fen} />}
        {!playing && <After game={game} seated={seated} busy={busy} run={run} fen={fen} progress={progress} best={best} setBest={setBest} ply={ply} here={here} letters={letters} />}
      </div>
      {game.analysis && game.moves.length > 1 && <Graph analysis={game.analysis} moves={game.moves} ply={ply} jump={jump} letters={letters} first={turnOf(game.start)} />}
    </main>
  );
}

function Mute() {
  const [off, setOff] = useState(muted.value);
  return <button aria-label="Son des coups" aria-pressed={!off} onClick={() => { muted.value = !off; localStorage.setItem("roque.muet", !off ? "oui" : "non"); setOff(!off); }}><Icon name={off ? "mute" : "sound"} /></button>;
}

function Strip({ game, side, left, fen, playing }: { game: Game; side: Side; left: number; fen: string; playing: boolean }) {
  const p = game[side], { points, extra } = balance(fen, side), linked = p.id !== null && !p.name.startsWith("Passant");
  return (
    <div className="strip">
      <span className={`chip ${side}`} aria-hidden="true" />
      <span className="who">{linked ? <a href={`/joueur/${encodeURIComponent(p.name)}`}>{p.name}</a> : <span>{p.name}</span>}
        {p.rating !== null && <small>{p.rating}</small>}{p.gain !== null && <small className={p.gain < 0 ? "loss" : "gain"}>{p.gain < 0 ? "−" : "+"}{Math.abs(p.gain)}</small>}
        {playing && !p.online && <small className="away">hors ligne</small>}</span>
      <span className="taken" aria-label={points > 0 ? `${points} points de plus` : undefined} role={points > 0 ? "img" : undefined}>{extra.map((k, i) => <Piece key={i} piece={side === "white" ? k : k.toUpperCase()} />)}{points > 0 && <small>+{points}</small>}</span>
      {game.minutes !== null && <Digits ms={left} active={game.running && game.turn === side} />}
    </div>
  );
}

function Moves({ game, ply, jump, letters }: { game: Game; ply: number; jump: (n: number) => void; letters: Letters }) {
  const box = useRef<HTMLOListElement>(null), black = turnOf(game.start) === "black";
  useEffect(() => { const b = box.current, on = b?.querySelector<HTMLElement>('[aria-current="true"]'); if (b) b.scrollTop = on ? on.offsetTop - b.clientHeight / 2 : ply ? b.scrollHeight : 0; }, [ply, game.moves.length]);
  if (!game.moves.length) return null;
  const cells: (number | null)[] = black ? [null, ...game.moves.keys()] : [...game.moves.keys()], first = +(game.start.split(" ")[5] ?? 1);
  const cell = (i: number | null | undefined) => {
    if (i === null || i === undefined) return <span className="none">{i === null ? "…" : ""}</span>;
    const j = game.analysis?.evals[i]?.judgment;
    return <button className={j} aria-current={ply === i + 1 || undefined} title={j && JUDGMENTS[j].label} onClick={() => jump(i + 1)}>{written(game.moves[i]!.san, letters)}{j && <sup>{JUDGMENTS[j].mark}</sup>}</button>;
  };
  return <ol className="moves" ref={box} tabIndex={0} aria-label="Coups joués">{Array.from({ length: Math.ceil(cells.length / 2) }, (_, r) => <li key={r}><span className="number">{first + r}</span>{cell(cells[r * 2])}{cell(cells[r * 2 + 1])}</li>)}</ol>;
}

type Run = (a: () => Promise<unknown>) => Promise<boolean>;
function Actions({ game, side, busy, run, play, letters, fen }: { game: Game; side: Side; busy: boolean; run: Run; play?: (u: string) => void; letters: Letters; fen: string }) {
  const act = (a: string) => void run(() => call("POST", `/games/${game.id}/${a}`));
  const [sure, setSure] = useState(false), [text, setText] = useState(""), [wrong, setWrong] = useState(false);
  const gone = game[`${other(side)}Away`], [ready, setReady] = useState(false);
  useEffect(() => { setReady(false); if (gone === undefined || game.level) return; const t = setTimeout(() => setReady(true), Math.max(0, game.claimAfter - gone + 200)); return () => clearTimeout(t); }, [gone, game.claimAfter, game.level]);
  useEffect(() => { if (!sure) return; const t = setTimeout(() => setSure(false), 4000); return () => clearTimeout(t); }, [sure]);
  const early = game.moves.length < 2;
  return (
    <div className="actions">
      {game.offer === other(side) && <div className="notice" role="alert"><p>Votre adversaire propose la nulle.</p><button className="primary" disabled={busy} onClick={() => act("draw")}>Accepter</button><button disabled={busy} onClick={() => act("decline")}>Refuser</button></div>}
      {ready && <div className="notice" role="alert"><p>Votre adversaire est parti.</p><button className="primary" disabled={busy} onClick={() => act("claim")}>Réclamer le gain</button></div>}
      <div className="row">
        {early ? <button disabled={busy} onClick={() => act("abort")}><Icon name="close" />Annuler</button>
          : <button className={sure ? "danger" : ""} disabled={busy} onClick={() => (sure ? act("resign") : setSure(true))}><Icon name="flag" />{sure ? "Confirmer l'abandon" : "Abandonner"}</button>}
        {!early && <button disabled={busy || game.offer === side} onClick={() => act("draw")}><Icon name="half" />{game.claimable ? "Réclamer la nulle" : game.offer === side ? "Nulle proposée" : "Proposer la nulle"}</button>}
        {game.level !== null && <button disabled={busy || game.moves.length < (game.turn === side ? 2 : 1)} onClick={() => act("takeback")}><Icon name="undo" />Reprendre</button>}
      </div>
      <form className="typed" onSubmit={(e) => { e.preventDefault(); const u = play && typed(text, fen, game.legal, letters); setWrong(!u); if (u) { play!(u); setText(""); } }}>
        <label htmlFor="typed">Coup au clavier</label>
        <input id="typed" value={text} autoComplete="off" spellCheck={false} placeholder={letters === "fr" ? "Cf3" : "Nf3"} aria-invalid={wrong} onChange={(e) => { setText(e.target.value); setWrong(false); }} />
        <button disabled={!play || !text}>Jouer</button>
        {wrong && <p className="error" role="alert">{play ? "Ce coup n'est pas possible, ou il y en a deux." : "Ce n'est pas à vous de jouer."}</p>}
      </form>
    </div>
  );
}

function After({ game, seated, busy, run, fen, progress, best, setBest, ply, here, letters }: { game: Game; seated: Side | null; busy: boolean; run: Run; fen: string; progress?: { done: number; total: number }; best: boolean; setBest: (b: boolean) => void; ply: number; here?: Eval; letters: Letters }) {
  const { me, signIn } = useSession();
  const [asked, setAsked] = useState(false);
  const judged = game.analysis?.evals[ply - 1], j = judged?.judgment;
  const report = (s: Side) => { const r = game.analysis![s]; return <tr><th scope="row"><span className={`chip ${s}`} aria-hidden="true" />{game[s].name}</th><td>{r.accuracy} %</td><td>{r.slips}</td><td>{r.mistakes}</td><td>{r.blunders}</td></tr>; };
  return (
    <div className="actions">
      {seated && game.status !== "aborted" && !game.rematch && (game.level !== null || Date.now() - (game.ended ?? 0) < 8 * 60_000) && <div className={game.again === other(seated) ? "notice" : "row"}>{game.again === other(seated) && <p>Votre adversaire veut une revanche.</p>}<button className="primary" disabled={busy || game.again === seated} onClick={() => void run(() => call("POST", `/games/${game.id}/rematch`))}>{game.again === seated ? "Revanche proposée…" : "Revanche"}</button></div>}
      {game.rematch && <a className="button" href={`/partie/${game.rematch}`}>Voir la revanche</a>}
      {game.analysis ? (
        <>
          <p className="insight" aria-live="polite">{here && <b className="score">{score(here)}</b>}{j && judged?.line.length ? <span><b className={j}>{JUDGMENTS[j].label}.</b> Il fallait {written(judged.line.slice(0, 5).join(" "), letters)}.</span> : here?.line.length ? <span>Suite conseillée : {written(here.line.slice(0, 6).join(" "), letters)}</span> : <span>La partie est finie.</span>}</p>
          <table className="report"><thead><tr><th scope="col"><span className="hidden">Joueur</span></th><th scope="col">Précision</th><th scope="col" title="Imprécisions">Impr.</th><th scope="col">Erreurs</th><th scope="col">Gaffes</th></tr></thead><tbody>{report("white")}{report("black")}</tbody></table>
          <label className="check"><input type="checkbox" checked={best} onChange={(e) => setBest(e.target.checked)} />Montrer le meilleur coup</label>
        </>
      ) : game.moves.length > 0 && (progress || game.analysing || asked ? <div className="progress"><p role="status">Analyse en cours{progress ? ` : ${progress.done} coups sur ${progress.total}` : "…"}</p><progress max={progress?.total ?? 1} value={progress?.done ?? 0} aria-label="Avancement de l'analyse" /></div>
        : <button disabled={busy} onClick={() => (member(me) ? void run(() => call("POST", `/games/${game.id}/analysis`)).then(setAsked) : signIn())}>{member(me) ? "Analyser la partie" : "Se connecter pour analyser"}</button>)}
      <div className="row"><a className="button" href={`/analyse?fen=${encodeURIComponent(fen)}`}><Icon name="look" />Explorer d'ici</a><a className="button" href={`/api/games/${game.id}/pgn`} download><Icon name="down" />PGN</a>
        {game.owner !== null && game.owner === me?.id && <button disabled={busy} onClick={() => void run(async () => { await call("DELETE", `/games/${game.id}`); go(`/joueur/${encodeURIComponent(me!.name)}`); })}><Icon name="trash" />Supprimer</button>}</div>
    </div>
  );
}

function Bar({ e, view }: { e?: Eval; view: Side }) {
  const w = e ? chances(e) : 50;
  return <div className={`bar ${view}`} role="img" aria-label={e ? `Évaluation : ${score(e)}` : "Pas d'évaluation"}><span style={{ transform: `scaleY(${w / 100})` }} /></div>;
}

/** Les chances des blancs au fil de la partie. On clique pour y revenir. */
function Graph({ analysis, moves, ply, jump, letters, first }: { analysis: Analysis; moves: Move[]; ply: number; jump: (n: number) => void; letters: Letters; first: Side }) {
  const [over, setOver] = useState<number | null>(null);
  const n = moves.length, x = (i: number) => (i / n) * 1000, y = (i: number) => 100 - chances(analysis.evals[i]!);
  const line = analysis.evals.map((_, i) => `${i ? "L" : "M"}${x(i).toFixed(1)} ${y(i).toFixed(1)}`).join("");
  const where = (e: React.PointerEvent | React.MouseEvent) => { const r = e.currentTarget.getBoundingClientRect(); return Math.max(0, Math.min(n, Math.round(((e.clientX - r.left) / r.width) * n))); };
  const h = over ?? ply, m = moves[h - 1], j = analysis.evals[h - 1]?.judgment, number = (i: number) => `${Math.floor((i + (first === "black" ? 1 : 0)) / 2) + 1}${(i + (first === "black" ? 1 : 0)) % 2 ? "…" : "."}`;
  return (
    <figure className="graph">
      <figcaption>Chances des blancs <span>{m ? `${number(h - 1)} ${written(m.san, letters)}` : "Début"}, {Math.round(100 - y(h))} %{j ? `, ${JUDGMENTS[j].label.toLowerCase()}` : ""}</span></figcaption>
      <div role="slider" tabIndex={0} aria-label="Position dans la partie" aria-valuemin={0} aria-valuemax={n} aria-valuenow={ply} aria-valuetext={m ? `${number(ply - 1)} ${written(moves[ply - 1]?.san ?? "", letters)}` : "Début"} onPointerMove={(e) => setOver(where(e))} onPointerLeave={() => setOver(null)} onClick={(e) => jump(where(e))}>
        <svg viewBox="0 0 1000 100" preserveAspectRatio="none" aria-hidden="true"><path className="area" d={`${line}L1000 100L0 100z`} /><path className="middle" d="M0 50H1000" /><path className="line" d={line} /><path className="now" d={`M${x(h)} 0V100`} /></svg>
        {analysis.evals.map((e, i) => e.judgment && e.judgment !== "slip" && <i key={i} className={e.judgment as Judgment} style={{ left: `${x(i + 1) / 10}%`, top: `${y(i + 1)}%` }} />)}
      </div>
    </figure>
  );
}
export const result = (s: string) => RESULTS[s] ?? "*";
