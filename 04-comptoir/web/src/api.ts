export interface User { id: number; email: string; name: string; admin: boolean }
export interface Product {
  id: number; name: string; category: string; description: string;
  priceCents: number; stock: number; active: boolean; version: number;
}
export type ProductForm = Omit<Product, "id" | "stock">;
export interface PageOf<T> { items: T[]; page: number; pages: number; total: number }
export type OrderStatus = "PENDING" | "PAID" | "SHIPPED" | "CANCELLED" | "EXPIRED";
export type PaymentStatus = "WAITING" | "FAILED" | "SUCCEEDED" | "REFUND_DUE";
export interface Order {
  id: number; status: OrderStatus; totalCents: number; createdAt: string; expiresAt: string;
  lines: { productId: number; productName: string; unitPriceCents: number; quantity: number }[];
  paymentReference: string; paymentStatus: PaymentStatus;
}
export interface Shortage { productId: number; available: number }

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

const csrfToken = () => /(?:^|; )XSRF-TOKEN=([^;]*)/.exec(document.cookie)?.[1];

async function request<T>(method: string, path: string, body?: unknown, extra: Record<string, string> = {}): Promise<T> {
  const headers: Record<string, string> = { ...extra };
  if (body !== undefined) headers["content-type"] = "application/json";
  const token = csrfToken();
  if (method !== "GET" && token) headers["x-xsrf-token"] = decodeURIComponent(token);
  let response: Response;
  try {
    response = await fetch(`/api${path}`, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) });
  } catch {
    throw new ApiError(0, "NETWORK", "Serveur injoignable. Vérifiez votre connexion, puis réessayez.");
  }
  if (response.status === 204) return undefined as T;
  const data = await response.json().catch(() => null);
  if (!response.ok) {
    if (data?.code === "UNAUTHENTICATED") onSignedOut();
    throw new ApiError(response.status, data?.code ?? "UNKNOWN", data?.message ?? "Le serveur a rencontré un problème.", data?.details);
  }
  return data as T;
}

const list = (path: string, q: string, page: number) => request<PageOf<Product>>("GET", `${path}?q=${encodeURIComponent(q)}&page=${page}`);

export const api = {
  session: () => request<{ user: User | null }>("GET", "/session"),
  login: (body: { email: string; password: string }) => request<{ user: User }>("POST", "/session", body),
  register: (body: { email: string; password: string; name: string }) => request<{ user: User }>("POST", "/accounts", body),
  logout: () => request<void>("DELETE", "/session"),
  products: (q: string, page: number) => list("/products", q, page),
  productsById: (ids: number[]) => request<Product[]>("GET", `/products/by-id?ids=${ids.join(",")}`),
  placeOrder: (key: string, items: { productId: number; quantity: number }[], expectedTotalCents: number) =>
    request<Order>("POST", "/orders", { items, expectedTotalCents }, { "idempotency-key": key }),
  orders: (page: number) => request<PageOf<Order>>("GET", `/orders?page=${page}`),
  order: (id: number) => request<Order>("GET", `/orders/${id}`),
  cancelOrder: (id: number) => request<Order>("POST", `/orders/${id}/cancel`),
  simulatePayment: (id: number, success: boolean) => request<void>("POST", `/simulator/orders/${id}/payment`, { success }),
  allProducts: (q: string, page: number) => list("/admin/products", q, page),
  createProduct: (product: ProductForm, stock: number) => request<Product>("POST", "/admin/products", { product, stock }),
  updateProduct: (id: number, product: ProductForm) => request<Product>("PUT", `/admin/products/${id}`, product),
  adjustStock: (id: number, delta: number) => request<{ stock: number }>("POST", `/admin/products/${id}/stock`, { delta }),
  ordersByStatus: (status: OrderStatus, page: number) => request<PageOf<Order>>("GET", `/admin/orders?status=${status}&page=${page}`),
  ship: (id: number) => request<void>("POST", `/admin/orders/${id}/ship`),
};
