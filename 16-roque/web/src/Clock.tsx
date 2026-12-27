import { useEffect, useState } from "react";
import { clock, type GameState, type Side } from "./chess";

/** Le temps qui reste, tel que le serveur l'a dit, moins ce qui s'est écoulé ici depuis. */
export function useLeft(game: GameState, received: number): Record<Side, number> {
  const [now, setNow] = useState(() => performance.now());
  useEffect(() => {
    setNow(performance.now());
    if (!game.running) return;
    const t = setInterval(() => setNow(performance.now()), 100);
    return () => clearInterval(t);
  }, [game.running, received]);
  const spent = game.running ? Math.max(0, now - received) : 0;
  return { white: (game.white.left ?? 0) - (game.turn === "white" ? spent : 0), black: (game.black.left ?? 0) - (game.turn === "black" ? spent : 0) };
}

/** Des chiffres de largeur égale, pour que rien ne tremble. */
export function Digits({ ms, active }: { ms: number; active: boolean }) {
  const text = clock(ms);
  return <span className={`digits${active ? " active" : ""}${ms < 20_000 ? " low" : ""}`} role="timer" aria-label={text}>{[...text].map((c, i) => <span key={i} aria-hidden="true" className={c >= "0" && c <= "9" ? "digit" : "mark"}>{c}</span>)}</span>;
}

/** Un cadran : la grande aiguille avance vers midi. Dans la dernière minute elle soulève le drapeau ; à zéro, il tombe. */
function Dial({ ms, active, x, fallen }: { ms: number; active: boolean; x: number; fallen: boolean }) {
  const minutes = ms / 60_000, angle = -(minutes % 60) * 6, hour = -(minutes / 60) * 30, second = -(ms / 1000 % 60) * 6;
  const lift = fallen ? 0 : Math.max(0, Math.min(1, 1 - ms / 60_000)) * 90;
  return (
    <g transform={`translate(${x} 58)`}>
      <circle r="43" className="rim" /><circle r="38" className="face" />
      {Array.from({ length: 60 }, (_, i) => <path key={i} d={i % 5 ? "M0-36v2" : "M0-36v5"} className={i % 5 ? "tick" : "tick big"} transform={`rotate(${i * 6})`} />)}
      <g transform={`translate(-1 -28) rotate(${90 - lift})`} className="flag"><path d="M0 0h12l-2.5 3 2.5 3H0z" /></g>
      <path d="M0 4v-20" className="hand hour" transform={`rotate(${hour})`} /><path d="M0 5v-31" className="hand" transform={`rotate(${angle})`} />
      <path d="M0 8v-38" className="hand second" transform={`rotate(${second})`} opacity={active ? 1 : 0.25} /><circle r="2.6" className="hub" />
    </g>
  );
}
/** La pendule à deux cadrans. Le bouton de qui réfléchit est levé. */
export function DoubleClock({ left, turn, running, bottom, status, reason }: { left: Record<Side, number>; turn: Side; running: boolean; bottom: Side; status: string; reason: string | null }) {
  const sides: Side[] = bottom === "white" ? ["white", "black"] : ["black", "white"];
  const lost = (s: Side) => reason === "time" && left[s] <= 0 && status !== "playing";
  return (
    <svg className="pendule" viewBox="0 0 216 124" aria-hidden="true">
      {sides.map((s, i) => <rect key={s} x={34 + i * 108} y={running && turn === s ? 0 : 5} width="40" height="14" rx="4" className={running && turn === s ? "button up" : "button"} />)}
      <rect y="9" width="216" height="115" rx="16" className="case" />
      <g transform="translate(0 10)">{sides.map((s, i) => <Dial key={s} x={54 + i * 108} ms={Math.max(0, left[s])} active={running && turn === s} fallen={lost(s)} />)}</g>
      <circle cx="54" cy="117" r="3.5" className="white" transform={bottom === "white" ? "" : "translate(108 0)"} /><circle cx="54" cy="117" r="3.5" className="black" transform={bottom === "black" ? "" : "translate(108 0)"} />
    </svg>
  );
}
