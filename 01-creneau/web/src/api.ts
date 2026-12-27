export interface User { id: number; email: string; name: string; role: "member" | "admin" }
export interface Room { id: number; name: string; capacity: number; equipment: string[]; opensAt: number; closesAt: number; active: boolean }
export interface Booking {
  id: number; roomId: number; roomName: string; userId: number; userName: string;
  seriesId: string | null; title: string; date: string; start: number; end: number; startsAt: string;
}
export interface Settings { timeZone: string; horizonDays: number }
export interface BookingInput { roomId: number; title: string; date: string; start: number; end: number; weeks: number }

export class ApiError extends Error {
  constructor(readonly status: number, readonly code: string, message: string, readonly details?: unknown) {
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
  settings: () => request<Settings>("GET", "/settings"),
  me: () => request<{ user: User }>("GET", "/auth/me"),
  login: (body: { email: string; password: string }) => request<{ user: User }>("POST", "/auth/login", body),
  register: (body: { email: string; password: string; name: string }) => request<{ user: User }>("POST", "/auth/register", body),
  logout: () => request<void>("POST", "/auth/logout"),
  rooms: () => request<{ rooms: Room[] }>("GET", "/rooms"),
  saveRoom: ({ id, ...room }: Omit<Room, "id"> & { id?: number }) =>
    request<{ room: Room }>(id ? "PUT" : "POST", id ? `/rooms/${id}` : "/rooms", room),
  bookings: (date: string) => request<{ bookings: Booking[] }>("GET", `/bookings?date=${date}`),
  mine: () => request<{ bookings: Booking[] }>("GET", "/bookings/mine"),
  book: (body: BookingInput) => request<{ bookings: Booking[] }>("POST", "/bookings", body),
  cancel: (id: number, scope: "one" | "series") => request<{ cancelled: number }>("DELETE", `/bookings/${id}?scope=${scope}`),
};
