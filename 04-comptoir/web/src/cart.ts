import { useSyncExternalStore } from "react";
import type { Product, Shortage } from "./api";

export const MAX_QUANTITY = 99;
export interface CartLine { productId: number; quantity: number }
/**
 * La clé identifie la commande que ce panier deviendra. Elle change avec le contenu, mais pas quand on
 * réessaie : si la réponse du serveur s'est perdue, renvoyer le même panier retrouve la commande déjà passée.
 */
export interface Cart { key: string; lines: CartLine[] }

export const emptyCart = (): Cart => ({ key: crypto.randomUUID(), lines: [] });

export function setQuantity(cart: Cart, productId: number, quantity: number): Cart {
  const wanted = Math.min(MAX_QUANTITY, Math.max(0, Math.trunc(quantity)));
  const current = cart.lines.find((l) => l.productId === productId);
  if ((current?.quantity ?? 0) === wanted) return cart;
  const lines = !current
    ? [...cart.lines, { productId, quantity: wanted }]
    : wanted === 0
      ? cart.lines.filter((l) => l !== current)
      : cart.lines.map((l) => (l === current ? { ...l, quantity: wanted } : l));
  return { key: crypto.randomUUID(), lines };
}

export const quantityOf = (cart: Cart, productId: number) => cart.lines.find((l) => l.productId === productId)?.quantity ?? 0;
export const countItems = (cart: Cart) => cart.lines.reduce((n, l) => n + l.quantity, 0);

export function totalCents(cart: Cart, products: Product[]): number {
  return cart.lines.reduce((sum, l) => sum + l.quantity * (products.find((p) => p.id === l.productId)?.priceCents ?? 0), 0);
}

/** Lignes que le stock connu ne permet pas de servir. Un article absent n'est plus vendu. */
export function shortagesOf(cart: Cart, products: Product[]): Shortage[] {
  return cart.lines
    .map((l) => ({ productId: l.productId, quantity: l.quantity, available: products.find((p) => p.id === l.productId)?.stock ?? 0 }))
    .filter((l) => l.available < l.quantity)
    .map(({ productId, available }) => ({ productId, available }));
}

/** Relit un panier enregistré en se méfiant de son contenu. */
export function parseCart(text: string | null): Cart {
  try {
    const value = JSON.parse(text ?? "null") as Partial<Cart> | null;
    const valid = (l: CartLine) => Number.isSafeInteger(l?.productId) && Number.isInteger(l?.quantity) && l.quantity >= 1 && l.quantity <= MAX_QUANTITY;
    if (typeof value?.key === "string" && Array.isArray(value.lines) && value.lines.every(valid)) return { key: value.key, lines: value.lines };
  } catch { /* contenu illisible : panier vide */ }
  return emptyCart();
}

const STORAGE_KEY = "comptoir.panier";
let current: Cart | undefined;
const listeners = new Set<() => void>();
const read = () => (current ??= parseCart(localStorage.getItem(STORAGE_KEY)));

export function updateCart(change: (cart: Cart) => Cart) {
  // Relu à chaque fois : un autre onglet a pu modifier le panier.
  current = change(parseCart(localStorage.getItem(STORAGE_KEY)));
  localStorage.setItem(STORAGE_KEY, JSON.stringify(current));
  listeners.forEach((l) => l());
}

function subscribe(listener: () => void) {
  const fromOtherTab = (e: StorageEvent) => {
    if (e.key !== STORAGE_KEY && e.key !== null) return;
    current = undefined;
    listener();
  };
  listeners.add(listener);
  addEventListener("storage", fromOtherTab);
  return () => {
    listeners.delete(listener);
    removeEventListener("storage", fromOtherTab);
  };
}

export const useCart = () => useSyncExternalStore(subscribe, read);
