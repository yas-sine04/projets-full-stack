export interface Place { lat: number; lon: number }
export interface Vehicle { name: string; capacity: number; start: number; end: number }
export interface Stop { name: string; at: Place; demand: number; service: number; open: number; close: number }
/** Heures en minutes depuis minuit. */
export interface PlanContent { name: string; date: string; speedKmh: number; depot: Place; vehicles: Vehicle[]; stops: Stop[] }
/** Heures en secondes depuis minuit ; stop et vehicle sont des positions dans les listes de PlanContent. */
export interface Visit { stop: number; arrival: number; begin: number; departure: number }
export interface Route { vehicle: number; departure: number; arrival: number; meters: number; load: number; visits: Visit[] }
export type Reason = "TOO_LARGE" | "UNREACHABLE" | "NO_ROOM";
export interface Solution { routes: Route[]; unassigned: { stop: number; reason: Reason }[]; meters: number }
export interface Plan { id: number; version: number; content: PlanContent; solution: Solution | null }
export interface Summary { id: number; name: string; date: string; stops: number; vehicles: number; unassigned: number | null; meters: number | null }
export interface Progress {
  state: "IDLE" | "WAITING" | "RUNNING" | "DONE" | "DISCARDED" | "FAILED";
  elapsedMillis: number; limitMillis: number; iterations: number; solution: Solution | null;
}

export class ApiError extends Error {
  constructor(readonly status: number, readonly code: string, message: string) {
    super(message);
  }
}

let onSignedOut = () => {};
/** Appelé quand le serveur ne reconnaît plus la session. */
export function setSignedOutHandler(handler: () => void) {
  onSignedOut = handler;
}

/** « stops[3].name » devient « Livraison 4 : … », pour que l'erreur désigne la bonne ligne. */
export function describeError(message: string, field: string | null | undefined): string {
  const match = /^(?:content\.)?(stops|vehicles)\[(\d+)\]/.exec(field ?? "");
  return match ? `${match[1] === "stops" ? "Livraison" : "Véhicule"} ${Number(match[2]) + 1} : ${message}` : message;
}

async function request<T>(method: string, path: string, body?: unknown): Promise<T> {
  let response: Response;
  try {
    response = await fetch(`/api${path}`, {
      method,
      headers: body === undefined ? undefined : { "content-type": "application/json" },
      body: body === undefined ? undefined : JSON.stringify(body),
    });
  } catch {
    throw new ApiError(0, "NETWORK", "Serveur injoignable. Vérifiez votre connexion, puis réessayez.");
  }
  const data = await response.json().catch(() => undefined);
  if (!response.ok) {
    if (data?.code === "UNAUTHENTICATED") onSignedOut();
    throw new ApiError(response.status, data?.code ?? "UNKNOWN", describeError(data?.message ?? "Le serveur a rencontré un problème.", data?.field));
  }
  return data as T;
}

export const api = {
  session: () => request<{ email: string | null }>("GET", "/session"),
  login: (body: { email: string; password: string }) => request<{ email: string }>("POST", "/session", body),
  register: (body: { email: string; password: string }) => request<{ email: string }>("POST", "/accounts", body),
  logout: () => request<void>("DELETE", "/session"),
  plans: () => request<Summary[]>("GET", "/plans"),
  plan: (id: number) => request<Plan>("GET", `/plans/${id}`),
  create: (content: PlanContent) => request<Plan>("POST", "/plans", content),
  save: (id: number, version: number, content: PlanContent) => request<Plan>("PUT", `/plans/${id}`, { version, content }),
  remove: (id: number) => request<void>("DELETE", `/plans/${id}`),
  optimise: (id: number, seconds: number) => request<void>("POST", `/plans/${id}/optimisation`, { seconds }),
  stop: (id: number) => request<void>("DELETE", `/plans/${id}/optimisation`),
};

/** Suit un calcul jusqu'à sa fin. EventSource se reconnecte seul après une coupure. Renvoie de quoi arrêter. */
export function follow(id: number, onProgress: (progress: Progress) => void, onLost: () => void): () => void {
  const source = new EventSource(`/api/plans/${id}/optimisation`);
  source.onmessage = (event) => {
    const progress = JSON.parse(event.data) as Progress;
    if (progress.state !== "WAITING" && progress.state !== "RUNNING") source.close();
    onProgress(progress);
  };
  source.onerror = () => {
    if (source.readyState === EventSource.CLOSED) onLost();
  };
  return () => source.close();
}
