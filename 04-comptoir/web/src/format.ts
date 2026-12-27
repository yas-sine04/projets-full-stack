import type { Order } from "./api";

const money = new Intl.NumberFormat("fr-FR", { style: "currency", currency: "EUR" });
const dateTime = new Intl.DateTimeFormat("fr-FR", { dateStyle: "long", timeStyle: "short" });

export const euros = (cents: number) => money.format(cents / 100);
export const when = (iso: string) => dateTime.format(new Date(iso));

/** Montant saisi en euros, converti en centimes sans passer par les nombres à virgule. */
export function parseEuros(text: string): number | null {
  const match = /^(\d{1,7})(?:[.,](\d{1,2}))?$/.exec(text.replace(/\s/g, ""));
  return match ? Number(match[1]) * 100 + Number((match[2] ?? "").padEnd(2, "0")) : null;
}

export function remaining(until: string, now: number): string | null {
  const seconds = Math.ceil((Date.parse(until) - now) / 1000);
  if (seconds <= 0) return null;
  return seconds >= 60 ? `${Math.floor(seconds / 60)} min ${String(seconds % 60).padStart(2, "0")} s` : `${seconds} s`;
}

export function statusLabel(order: Order): string {
  if (order.paymentStatus === "REFUND_DUE") return "Remboursement en cours";
  return { PENDING: "À payer", PAID: "Payée, en préparation", SHIPPED: "Expédiée", CANCELLED: "Annulée", EXPIRED: "Expirée" }[order.status];
}
