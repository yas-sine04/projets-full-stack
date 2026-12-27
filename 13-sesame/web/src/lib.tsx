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

let confirmIdentity: () => Promise<boolean> = async () => false;
export function setConfirmHandler(handler: () => Promise<boolean>) {
  confirmIdentity = handler;
}

/** Appelle le serveur. S'il veut que la personne confirme son identité, le lui demande puis recommence une fois. */
export async function call<T = void>(method: string, path: string, body?: unknown): Promise<T> {
  try {
    return await send<T>(method, path, body);
  } catch (e) {
    if (e instanceof ApiError && e.code === "CONFIRM" && (await confirmIdentity())) return send<T>(method, path, body);
    throw e;
  }
}

async function send<T>(method: string, path: string, body?: unknown): Promise<T> {
  let response: Response;
  try {
    response = await fetch(`/api${path}`, method === "GET" ? undefined : { method, headers: { "content-type": "application/json" }, body: JSON.stringify(body ?? {}) });
  } catch {
    throw new ApiError(0, "NETWORK", "Serveur injoignable. Vérifiez votre connexion, puis réessayez.");
  }
  const data = await response.json().catch(() => undefined);
  if (!response.ok) {
    if (data?.code === "SIGNED_OUT") onSignedOut();
    throw new ApiError(response.status, data?.code ?? "UNKNOWN", data?.message ?? "Le serveur a rencontré un problème.");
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
  if (link.origin !== location.origin || /^\/(api|oauth)\//.test(link.pathname)) return;
  if (link.hash && link.pathname + link.search === location.pathname + location.search) return;
  e.preventDefault();
  go(link.pathname + link.search + link.hash);
});

export function useLocation(): URL {
  const href = useSyncExternalStore((l) => { listeners.add(l); return () => listeners.delete(l); }, () => location.href);
  return new URL(href);
}

export function useTitle(title: string) {
  useEffect(() => { document.title = title ? `${title} | Sésame` : "Sésame"; }, [title]);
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
