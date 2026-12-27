/** Montants en centimes, toujours entiers : aucun arrondi caché. */
const EUROS = new Intl.NumberFormat("fr-FR", { minimumFractionDigits: 2, maximumFractionDigits: 2 });
export const euros = (cents: number) => EUROS.format((cents || 0) / 100).replace("-", "−");

/** « 1 234,5 » → 123450. null si ce n'est pas un montant positif. */
export function parseAmount(text: string): number | null {
  const clean = text.replace(/[\s\u00a0\u202f€]/g, "").replace(",", ".");
  if (!/^\d{1,11}(\.\d{0,2})?$|^\.\d{1,2}$/.test(clean)) return null;
  const [whole = "", part = ""] = clean.split(".");
  return Number(whole || 0) * 100 + Number(part.padEnd(2, "0"));
}

export const toInput = (cents: number) => (cents / 100).toFixed(2).replace(".", ",");
