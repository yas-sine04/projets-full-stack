import type { Role } from "./book";

export interface Account { id: number; email: string; name: string }
export interface Summary { id: number; title: string; role: Role; updatedAt: string }
export interface Member { id: number; name: string; email: string; role: Role }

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
    throw new ApiError(response.status, data?.code ?? "UNKNOWN", data?.message ?? "Le serveur a rencontré un problème.");
  }
  return data as T;
}

export const api = {
  session: () => request<Account | { id?: undefined }>("GET", "/session"),
  login: (body: { email: string; password: string }) => request<Account>("POST", "/session", body),
  register: (body: { email: string; name: string; password: string }) => request<Account>("POST", "/comptes", body),
  logout: () => request<void>("DELETE", "/session"),
  books: () => request<Summary[]>("GET", "/classeurs"),
  create: (title: string) => request<{ id: number }>("POST", "/classeurs", { title }),
  rename: (id: number, title: string) => request<{ title: string }>("PATCH", `/classeurs/${id}`, { title }),
  remove: (id: number) => request<void>("DELETE", `/classeurs/${id}`),
  members: (id: number) => request<Member[]>("GET", `/classeurs/${id}/membres`),
  removeMember: (id: number, member: number) => request<void>("DELETE", `/classeurs/${id}/membres/${member}`),
  share: (id: number, role: Role) => request<{ token: string }>("POST", `/classeurs/${id}/liens`, { role }),
  join: (token: string) => request<{ id: number }>("POST", "/invitations", { token }),
};

/** Code envoyé par le serveur quand il est inutile de se reconnecter. */
const GONE = 4003;

/** Connexion en direct, rétablie toute seule après une coupure. */
export class Live {
  private socket?: WebSocket;
  private timer?: ReturnType<typeof setTimeout>;
  private attempts = 0;
  private stopped = false;

  constructor(
    private readonly id: number,
    private readonly on: { message: (data: never) => void; online: (online: boolean) => void; gone: (reason: string) => void },
  ) {
    this.open();
    addEventListener("online", this.retryNow);
  }

  private open() {
    const socket = new WebSocket(`${location.origin.replace(/^http/, "ws")}/api/classeurs/${this.id}/direct`);
    this.socket = socket;
    socket.onmessage = (e) => {
      this.attempts = 0;
      this.on.message(JSON.parse(e.data) as never);
    };
    socket.onopen = () => this.on.online(true);
    socket.onclose = (e) => {
      if (this.stopped) return;
      this.on.online(false);
      if (e.code === GONE) {
        this.stop();
        this.on.gone(e.reason);
        return;
      }
      this.timer = setTimeout(() => this.open(), Math.min(10_000, 500 * 2 ** this.attempts++) * (0.7 + Math.random() * 0.6));
    };
  }

  private retryNow = () => {
    if (this.stopped || this.socket?.readyState !== WebSocket.CLOSED) return;
    clearTimeout(this.timer);
    this.open();
  };

  /** Sans connexion, rien n'est envoyé : les modifications en attente repartent à la réception de l'état complet. */
  send(message: unknown) {
    if (this.socket?.readyState === WebSocket.OPEN) this.socket.send(JSON.stringify(message));
  }

  stop() {
    this.stopped = true;
    clearTimeout(this.timer);
    removeEventListener("online", this.retryNow);
    this.socket?.close();
  }
}
