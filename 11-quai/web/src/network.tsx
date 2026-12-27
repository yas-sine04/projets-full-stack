import { createContext, useContext, useEffect, useMemo, useState } from "react";
import { call } from "./lib";
import { type Clock, clock } from "./time";
import { type Atlas, type Line, MODES, type Notice, type Station } from "./types";

export interface Network { atlas: Atlas; line: Map<string, Line>; station: Map<string, Station>; clock: Clock; notices: Notice[]; tick: number }
export const NetworkContext = createContext<Network>(null!);
export const useNetwork = () => useContext(NetworkContext);

/** Lit le réseau, puis le relit quand le serveur annonce un changement. tick augmente à chaque annonce. */
export function useLiveNetwork() {
  const [atlas, setAtlas] = useState<Atlas>();
  const [notices, setNotices] = useState<Notice[]>([]);
  const [tick, setTick] = useState(0);
  const [error, setError] = useState<unknown>();
  useEffect(() => {
    let current = true;
    Promise.all([call<Atlas>("GET", "/network"), call<Notice[]>("GET", "/disruptions")]).then(([a, n]) => {
      if (!current) return;
      setAtlas((old) => (old?.version === a.version ? old : a));
      setNotices(n);
      setError(undefined);
    }).catch((e) => current && setError(e));
    return () => { current = false; };
  }, [tick]);
  useEffect(() => {
    const source = new EventSource("/api/live");
    let known = false;
    // Après une coupure, des annonces ont pu être manquées : la reconnexion vaut une annonce.
    source.addEventListener("ready", () => { if (known) setTick((t) => t + 1); known = true; });
    source.addEventListener("change", () => setTick((t) => t + 1));
    return () => source.close();
  }, []);
  const network = useMemo<Network | undefined>(() => atlas && { atlas, notices, tick, line: new Map(atlas.lines.map((l) => [l.id, l])), station: new Map(atlas.stations.map((s) => [s.id, s])), clock: clock(atlas.zone) }, [atlas, notices, tick]);
  return { network, error, retry: () => setTick((t) => t + 1) };
}

export function Badge({ id }: { id: string | null }) {
  const line = useNetwork().line.get(id ?? "");
  return line ? <span className="badge" style={{ background: `#${line.color}`, color: `#${line.ink}` }}><span className="hidden">{MODES[line.mode]} </span>{line.name}</span> : null;
}

export function Late({ seconds }: { seconds: number }) {
  return seconds >= 60 ? <span className="late">retard {Math.round(seconds / 60)} min</span> : null;
}

export function NoticeText({ notice: n }: { notice: Notice }) {
  const { clock } = useNetwork();
  const trip = n.tripTime ? `Départ de ${clock.hour(n.tripTime)} vers ${n.headsign}, ${clock.day(n.tripTime)}` : `Course ${n.trip}`;
  const until = n.ends && <> jusqu'au {clock.day(n.ends)}, {clock.hour(n.ends)}</>;
  return (
    <p><Badge id={n.line} /> <strong>{n.kind === "CANCEL" ? <>{trip} : supprimé.</> : n.kind === "DELAY" ? <>{trip} : {n.minutes} min de retard{n.fromName && ` à partir de ${n.fromName}`}.</> : n.kind === "CLOSE" ? <>{n.stationName ?? n.station} : arrêt fermé{until}.</> : <>Information{until}.</>}</strong> {n.message}</p>
  );
}
