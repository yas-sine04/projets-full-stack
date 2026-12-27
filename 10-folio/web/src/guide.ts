import type { LineInput } from "./types";

export type Kind = "expense" | "income";
/** Taux de TVA français, en millièmes. */
export const RATES = [0, 55, 100, 200] as const;

/**
 * Lignes d'une opération courante, à partir de ce qu'on lit sur la facture : le total payé et le taux.
 * La TVA est la différence : l'écriture est donc toujours équilibrée, au centime près.
 */
export function guidedLines(kind: Kind, account: string, payment: string, total: number, rate: number): LineInput[] {
  const net = Math.round((total * 1000) / (1000 + rate));
  const vat = total - net;
  const line = (number: string, debit: number, credit: number) => ({ account: number, label: "", debit, credit });
  const asset = account.startsWith("2");
  const lines = kind === "expense"
    ? [line(account, net, 0), line(asset ? "44562" : "44566", vat, 0), line(payment, 0, total)]
    : [line(payment, total, 0), line(account, 0, net), line("44571", 0, vat)];
  return lines.filter((l) => l.debit + l.credit > 0);
}

/** Journal habituel d'une opération. */
export const journalFor = (kind: Kind, payment: string) => payment.startsWith("5") ? "BQ" : kind === "expense" ? "AC" : "VE";
