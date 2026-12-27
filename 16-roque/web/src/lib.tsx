import { type ReactNode, useCallback, useEffect, useRef, useState, useSyncExternalStore } from "react";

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

export async function call<T = void>(method: string, path: string, body?: unknown, signal?: AbortSignal): Promise<T> {
  let response: Response;
  try {
    response = await fetch(`/api${path}`, method === "GET" ? { signal } : { method, headers: { "content-type": "application/json" }, body: JSON.stringify(body ?? {}) });
  } catch (e) {
    if (signal?.aborted) throw e;
    throw new ApiError(0, "NETWORK", "Serveur injoignable. Vérifiez votre connexion, puis réessayez.");
  }
  const data = await response.json().catch(() => undefined);
  if (!response.ok) {
    if (data?.code === "SIGNED_OUT") onSignedOut();
    throw new ApiError(response.status, data?.code ?? "UNKNOWN", data?.message ?? data?.error ?? "Le serveur a rencontré un problème.");
  }
  return data as T;
}

export const query = (values: Record<string, string | number | string[] | null | undefined>) => {
  const search = new URLSearchParams();
  for (const [key, value] of Object.entries(values)) for (const v of Array.isArray(value) ? value : [value]) if (v !== undefined && v !== null && v !== "") search.append(key, String(v));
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
  useEffect(() => { document.title = title ? `${title} | Roque` : "Roque"; }, [title]);
}

// Le canal en direct : une seule liaison pour toute la page, rétablie toute seule.

type Told = Record<string, any> & { type: string };
const hearers = new Set<(m: Told) => void>(), topics = new Map<string, number>(), linked = new Set<() => void>();
let socket: WebSocket | null = null, up = true, last = 0, wait = 500, retry = 0;
const setUp = (v: boolean) => { if (v !== up) { up = v; linked.forEach((l) => l()); } };
const send = (m: unknown) => { if (socket?.readyState === WebSocket.OPEN) socket.send(JSON.stringify(m)); };

export function connect() {
  clearTimeout(retry);
  const old = socket, s = new WebSocket(`${location.origin.replace("http", "ws")}/api/live`);
  socket = s;
  old?.close();
  last = Date.now();
  s.onmessage = (e) => {
    if (s !== socket) return;
    last = Date.now();
    const m = JSON.parse(e.data as string) as Told;
    if (m.type === "hello") { wait = 500; setUp(true); for (const t of topics.keys()) send({ do: "watch", topic: t }); }
    hearers.forEach((h) => h(m));
  };
  s.onclose = () => { if (s !== socket) return; setUp(false); retry = window.setTimeout(connect, wait); wait = Math.min(wait * 2, 8000); };
}
/** Une liaison morte ne se ferme pas toujours : sans nouvelles, on en ouvre une autre. */
setInterval(() => { if (!socket) return; if (socket.readyState === WebSocket.OPEN && Date.now() - last > 25_000) { setUp(false); connect(); } else send({ do: "ping" }); }, 10_000);
/** Après un changement de compte, le serveur doit savoir qui écoute. Attend que ce soit fait. */
export const reconnect = () => new Promise<void>((done) => { const h = (m: Told) => { if (m.type === "hello") { hearers.delete(h); done(); } }; hearers.add(h); connect(); });
export const useLinked = () => useSyncExternalStore((l) => { linked.add(l); return () => linked.delete(l); }, () => up);

/** Écoute un sujet. « watching » arrive quand le serveur a pris note : c'est alors qu'il faut relire. */
export function useLive(topic: string | null, hear: (m: Told) => void) {
  const latest = useRef(hear);
  latest.current = hear;
  useEffect(() => {
    const h = (m: Told) => latest.current(m);
    hearers.add(h);
    if (topic) { topics.set(topic, (topics.get(topic) ?? 0) + 1); send({ do: "watch", topic }); }
    return () => { hearers.delete(h); if (topic) { const n = topics.get(topic)! - 1; if (n) topics.set(topic, n); else { topics.delete(topic); send({ do: "unwatch", topic }); } } };
  }, [topic]);
}

/** Lit une adresse de l'API. path null : rien à lire. */
export function useData<T>(path: string | null) {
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

export const plural = (count: number, one: string, many = `${one}s`) => `${count.toLocaleString("fr-FR")} ${count > 1 ? many : one}`;

export const day = (at: number) => new Date(at).toLocaleDateString("fr-FR", { day: "numeric", month: "short", year: new Date(at).getFullYear() === new Date().getFullYear() ? undefined : "numeric" });
