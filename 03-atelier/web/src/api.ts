export type Role = "owner" | "editor" | "viewer";
export interface User { id: number; email: string; name: string }
export interface Column { id: number; name: string }
export interface Card { id: number; columnId: number; title: string; description: string; assigneeId: number | null; dueOn: string | null; version: number }
export interface Member { userId: number; name: string; email: string; role: Role }
export interface Board { id: number; name: string; seq: number; columns: Column[]; cards: Card[]; members: Member[] }
export interface BoardSummary { id: number; name: string; role: Role; cards: number }

/** Les effets possibles sur un tableau, tels que le serveur les numérote et les diffuse. */
export type Change =
  | { type: "board.renamed"; data: { name: string } }
  | { type: "column.created" | "column.renamed"; data: { column: Column } }
  | { type: "column.moved"; data: { columnId: number; index: number; name?: string } }
  | { type: "column.deleted"; data: { columnId: number; name?: string } }
  | { type: "card.created" | "card.updated"; data: { card: Card } }
  | { type: "card.moved"; data: { cardId: number; columnId: number; index: number; title?: string; from?: string; to?: string } }
  | { type: "card.deleted"; data: { cardId: number; title?: string } }
  | { type: "member.added" | "member.updated"; data: { member: Member } }
  | { type: "member.removed"; data: { userId: number; name?: string } };
export type BoardEvent = Change & { seq: number; actorId: number; at: string };
export type Activity = Change & { seq: number; actor: string; at: string };
export type CardPatch = Partial<Pick<Card, "title" | "description" | "assigneeId" | "dueOn">>;

export class ApiError extends Error {
  constructor(readonly status: number, readonly code: string, message: string, readonly details?: unknown) {
    super(message);
  }
}
export const messageOf = (e: unknown) => (e instanceof Error ? e.message : "Une erreur est survenue.");

let onSignedOut = () => {};
export function setSignedOutHandler(handler: () => void) {
  onSignedOut = handler;
}
export const signedOut = () => onSignedOut();

async function request<T>(method: string, path: string, body?: unknown): Promise<T> {
  let response: Response;
  try {
    response = await fetch(`/api${path}`, {
      method,
      headers: body === undefined ? undefined : { "content-type": "application/json" },
      body: body === undefined ? undefined : JSON.stringify(body),
    });
  } catch {
    throw new ApiError(0, "NETWORK", "Serveur injoignable. Vérifiez votre connexion.");
  }
  if (response.status === 204) return undefined as T;
  const data = await response.json().catch(() => null);
  if (!response.ok) {
    if (data?.code === "UNAUTHENTICATED") onSignedOut();
    throw new ApiError(response.status, data?.code ?? "UNKNOWN", data?.message ?? "Le serveur a rencontré un problème.", data?.details);
  }
  return data as T;
}

export const api = {
  me: () => request<User>("GET", "/auth/me"),
  login: (b: { email: string; password: string }) => request<User>("POST", "/auth/login", b),
  register: (b: { email: string; password: string; name: string }) => request<User>("POST", "/auth/register", b),
  logout: () => request<void>("POST", "/auth/logout"),
  boards: () => request<BoardSummary[]>("GET", "/boards"),
  createBoard: (name: string) => request<BoardSummary>("POST", "/boards", { name }),
  board: (id: number) => request<Board>("GET", `/boards/${id}`),
  deleteBoard: (id: number) => request<void>("DELETE", `/boards/${id}`),
  activity: (id: number, before?: number) => request<Activity[]>("GET", `/boards/${id}/activity${before ? `?before=${before}` : ""}`),
};

/** Écritures sur un tableau : chacune renvoie l'événement qu'elle a produit. */
export const writes = (boardId: number) => {
  const send = (method: string, path: string, body?: unknown) => request<BoardEvent>(method, `/boards/${boardId}${path}`, body);
  return {
    rename: (name: string) => send("PATCH", "", { name }),
    addColumn: (name: string) => send("POST", "/columns", { name }),
    renameColumn: (id: number, name: string) => send("PATCH", `/columns/${id}`, { name }),
    moveColumn: (id: number, index: number) => send("POST", `/columns/${id}/move`, { index }),
    deleteColumn: (id: number) => send("DELETE", `/columns/${id}`),
    addCard: (columnId: number, title: string) => send("POST", "/cards", { columnId, title }),
    updateCard: (id: number, version: number, patch: CardPatch) => send("PATCH", `/cards/${id}`, { version, ...patch }),
    moveCard: (id: number, columnId: number, index: number) => send("POST", `/cards/${id}/move`, { columnId, index }),
    deleteCard: (id: number) => send("DELETE", `/cards/${id}`),
    invite: (email: string, role: Role) => send("POST", "/members", { email, role }),
    setRole: (userId: number, role: Role) => send("PATCH", `/members/${userId}`, { role }),
    removeMember: (userId: number) => send("DELETE", `/members/${userId}`),
  };
};
