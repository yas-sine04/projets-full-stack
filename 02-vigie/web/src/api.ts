export type State = "pending" | "up" | "down";
export interface Settings {
  name: string; url: string; intervalS: number; timeoutMs: number; expectedStatus: number;
  keyword: string; failureThreshold: number; paused: boolean; public: boolean;
}
export interface Check { at: number; ok: boolean; latencyMs: number }
export interface Monitor extends Settings {
  id: number; state: State; failures: number; lastCheckedAt: number | null; lastError: string;
  certExpiresAt: number | null; uptime: number | null; recent: Check[];
}
export interface Bucket { at: number; avgMs: number | null; maxMs: number | null; total: number; failed: number }
export interface Incident { id: number; startedAt: number; resolvedAt: number | null; cause: string }
export interface History { from: number; to: number; stepMs: number; buckets: Bucket[]; incidents: Incident[] }
export interface PublicMonitor {
  name: string; state: State; uptime: number | null; incidentSince: number | null; days: { at: number; uptime: number | null }[];
}
export type Range = "1h" | "24h" | "7d" | "30d";

export class ApiError extends Error {
  constructor(readonly status: number, message: string, readonly field?: string) {
    super(message);
  }
}
export const messageOf = (e: unknown) => (e instanceof Error ? e.message : "Une erreur est survenue.");

let onSignedOut = () => {};
export function setSignedOutHandler(handler: () => void) {
  onSignedOut = handler;
}

async function request<T>(method: string, path: string, body?: unknown): Promise<T> {
  let res: Response;
  try {
    res = await fetch(`/api${path}`, {
      method,
      headers: body === undefined ? undefined : { "content-type": "application/json" },
      body: body === undefined ? undefined : JSON.stringify(body),
    });
  } catch {
    throw new ApiError(0, "Serveur injoignable. Vérifiez votre connexion.");
  }
  const text = await res.text();
  let data: any = null;
  try {
    data = text ? JSON.parse(text) : null;
  } catch {
    /* réponse d'un intermédiaire, sans JSON : traitée par le message générique ci-dessous */
  }
  if (!res.ok) {
    if (data?.code === "UNAUTHENTICATED") onSignedOut();
    throw new ApiError(res.status, data?.message ?? "Le serveur a rencontré un problème.", data?.field);
  }
  return data as T;
}

export const api = {
  session: () => request<null>("GET", "/session"),
  login: (password: string) => request<null>("POST", "/login", { password }),
  logout: () => request<null>("POST", "/logout"),
  monitors: () => request<{ monitors: Monitor[] }>("GET", "/monitors"),
  save: (id: number | undefined, s: Settings) => request<Monitor>(id ? "PUT" : "POST", id ? `/monitors/${id}` : "/monitors", s),
  remove: (id: number) => request<null>("DELETE", `/monitors/${id}`),
  check: (id: number) => request<null>("POST", `/monitors/${id}/check`),
  history: (id: number, range: Range) => request<History>("GET", `/monitors/${id}/history?range=${range}`),
  status: () => request<{ monitors: PublicMonitor[]; updatedAt: number }>("GET", "/status"),
};
