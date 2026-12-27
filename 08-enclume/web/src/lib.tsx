import { createContext, type ReactNode, useCallback, useContext, useEffect, useRef, useState, useSyncExternalStore } from "react";

// Requêtes

export class ApiError extends Error {
  constructor(readonly status: number, readonly code: string, message: string) {
    super(message);
  }
}

let onSignedOut = () => {};
export function setSignedOutHandler(handler: () => void) {
  onSignedOut = handler;
}

export async function call<T = void>(method: string, path: string, body?: unknown): Promise<T> {
  let response: Response;
  try {
    response = await fetch(`/api${path}`, { method, headers: body === undefined ? undefined : { "content-type": "application/json" }, body: body === undefined ? undefined : JSON.stringify(body) });
  } catch {
    throw new ApiError(0, "NETWORK", "Serveur injoignable. Vérifiez votre connexion, puis réessayez.");
  }
  const data = await response.json().catch(() => undefined);
  if (!response.ok) {
    if (data?.code === "UNAUTHENTICATED") onSignedOut();
    throw new ApiError(response.status, data?.code ?? "UNKNOWN", data?.message ?? "Le serveur a rencontré un problème.");
  }
  return data as T;
}

export const query = (values: Record<string, string | number | boolean | null | undefined>) => {
  const search = new URLSearchParams();
  for (const [key, value] of Object.entries(values)) if (value !== undefined && value !== null && value !== "") search.set(key, String(value));
  return search.size ? `?${search}` : "";
};

// Navigation : de vraies adresses et de simples liens, interceptés ici.

const listeners = new Set<() => void>();
const changed = () => listeners.forEach((l) => l());
addEventListener("popstate", changed);

export function go(path: string, replace = false) {
  history[replace ? "replaceState" : "pushState"](null, "", path);
  scrollTo(0, 0);
  changed();
}

addEventListener("click", (e) => {
  const link = (e.target as Element).closest?.("a");
  if (!link || e.defaultPrevented || e.button !== 0 || e.metaKey || e.ctrlKey || e.shiftKey || e.altKey || link.target || link.hasAttribute("download")) return;
  if (link.origin !== location.origin || link.pathname.startsWith("/api/")) return;
  if (link.hash && link.pathname + link.search === location.pathname + location.search) return;
  e.preventDefault();
  go(link.pathname + link.search + link.hash);
});

export function useLocation(): URL {
  const href = useSyncExternalStore((l) => { listeners.add(l); return () => listeners.delete(l); }, () => location.href);
  return new URL(href);
}

export function useTitle(title: string) {
  useEffect(() => { document.title = title ? `${title} | Enclume` : "Enclume"; }, [title]);
}

// Temps réel : le serveur nomme les sujets qui ont changé, chaque écran relit les siens.

type Listener = (topics: ReadonlySet<string> | null) => void;
const LiveContext = createContext<Set<Listener> | null>(null);

export function LiveProvider({ path, children }: { path: string; children: ReactNode }) {
  const [subscribers] = useState(() => new Set<Listener>());
  useEffect(() => {
    let source: EventSource;
    let retry: ReturnType<typeof setTimeout>;
    let lost = false;
    const open = () => {
      source = new EventSource(`/api${path}/events`);
      source.onmessage = (e) => { const topics = new Set(String(e.data).split(" ")); subscribers.forEach((l) => l(topics)); };
      // Des annonces ont pu passer pendant la coupure : tout le monde relit.
      source.onopen = () => { if (lost) subscribers.forEach((l) => l(null)); lost = false; };
      source.onerror = () => {
        lost = true;
        // Le navigateur se reconnecte seul, sauf si le serveur a répondu par une erreur.
        if (source.readyState === EventSource.CLOSED) retry = setTimeout(open, 10_000);
      };
    };
    open();
    return () => { clearTimeout(retry); source.close(); };
  }, [path, subscribers]);
  return <LiveContext value={subscribers}>{children}</LiveContext>;
}

export function useLive(topics: string[], callback: () => void) {
  const subscribers = useContext(LiveContext);
  const latest = useRef(callback);
  useEffect(() => { latest.current = callback; });
  const key = topics.join(" ");
  useEffect(() => {
    if (!subscribers || !key) return;
    const wanted = key.split(" ");
    const listener: Listener = (changed) => { if (!changed || wanted.some((t) => changed.has(t))) latest.current(); };
    subscribers.add(listener);
    return () => { subscribers.delete(listener); };
  }, [subscribers, key]);
}

/** Lit une adresse de l'API, et la relit quand un des sujets change. path null : rien à lire. */
export function useData<T>(path: string | null, topics: string[] = []) {
  const [state, setState] = useState<{ path: string | null; data?: T; error?: unknown }>({ path });
  const current = useRef(0);
  const reload = useCallback(async () => {
    if (path === null) return;
    const request = ++current.current;
    try {
      const data = await call<T>("GET", path);
      if (request === current.current) setState({ path, data });
    } catch (error) {
      if (request === current.current) setState((s) => ({ path, data: s.path === path ? s.data : undefined, error }));
    }
  }, [path]);
  useEffect(() => { void reload(); return () => { current.current++; }; }, [reload]);
  useLive(topics, () => void reload());
  // Pendant un changement d'adresse, ne montre pas les données de la précédente.
  return state.path === path ? { data: state.data, error: state.error, reload } : { data: undefined, error: undefined, reload };
}

export function useAction() {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>();
  const run = useCallback(async (action: () => Promise<unknown>) => {
    setBusy(true);
    setError(undefined);
    try {
      await action();
      return true;
    } catch (e) {
      setError(e);
      return false;
    } finally {
      setBusy(false);
    }
  }, []);
  return { busy, error, run };
}

// Petits éléments communs

export function ErrorText({ error }: { error: unknown }) {
  return error ? <p role="alert" className="error">{error instanceof Error ? error.message : "Une erreur est survenue."}</p> : null;
}

/** Affiche le contenu quand il est là, l'erreur sinon. */
export function Loaded<T>({ from, children }: { from: { data?: T; error?: unknown }; children: (data: T) => ReactNode }) {
  if (from.data !== undefined) return <>{children(from.data)}</>;
  return from.error ? <ErrorText error={from.error} /> : <p className="muted" role="status">Chargement…</p>;
}

const RELATIVE = new Intl.RelativeTimeFormat("fr", { numeric: "auto" });
const FULL = new Intl.DateTimeFormat("fr-FR", { dateStyle: "long", timeStyle: "short" });
export function relative(date: Date, now = Date.now()): string {
  const seconds = (date.getTime() - now) / 1000;
  if (seconds > -45) return "à l'instant";
  for (const [unit, size, limit] of [["minute", 60, 60], ["hour", 3600, 24], ["day", 86400, 30], ["month", 2_629_800, 12]] as const) {
    const value = Math.round(seconds / size);
    if (-value < limit) return RELATIVE.format(Math.min(-1, value), unit);
  }
  return RELATIVE.format(Math.min(-1, Math.round(seconds / 31_557_600)), "year");
}
export const Ago = ({ date }: { date: string }) => <time dateTime={date} title={FULL.format(new Date(date))}>{relative(new Date(date))}</time>;

/** Le HTML vient du serveur, qui échappe tout ce que les gens écrivent. */
export const Prose = ({ html }: { html: string }) => <div className="prose" dangerouslySetInnerHTML={{ __html: html }} />;

export const plural = (count: number, one: string, many = `${one}s`) => `${count.toLocaleString("fr-FR")} ${count > 1 ? many : one}`;

const STATUS: Record<string, string> = { PENDING: "En attente", RUNNING: "En cours", SUCCESS: "Réussi", FAILED: "Échoué", CANCELED: "Annulé", WAITING: "Attend", READY: "Prêt", SKIPPED: "Ignoré" };
export const Status = ({ value }: { value: string }) => <span className={`status ${value.toLowerCase()}`}>{STATUS[value]}</span>;

const STATE: Record<string, string> = { OPEN: "Ouvert", CLOSED: "Fermé", MERGED: "Fusionné" };
export const State = ({ value, pull }: { value: string; pull: boolean }) => <span className={`state ${value.toLowerCase()}`}>{STATE[value]}{pull ? "e" : ""}</span>;

export const short = (sha: string) => sha.slice(0, 8);

export function CopyButton({ text }: { text: string }) {
  const [done, setDone] = useState(false);
  return <button type="button" onClick={() => void navigator.clipboard.writeText(text).then(() => { setDone(true); setTimeout(() => setDone(false), 2000); })}>{done ? "Copié" : "Copier"}</button>;
}

export function Secret({ value, children }: { value: string; children: ReactNode }) {
  return (
    <div className="callout" role="status">
      <p>{children}</p>
      <div className="row"><code className="secret">{value}</code><CopyButton text={value} /></div>
    </div>
  );
}
