/** Les heures sont des minutes depuis minuit, les dates des chaînes AAAA-MM-JJ, toujours dans le fuseau de l'établissement. */

export const formatTime = (m: number) => `${String(Math.floor(m / 60)).padStart(2, "0")}:${String(m % 60).padStart(2, "0")}`;

export function addDays(date: string, days: number): string {
  const d = new Date(`${date}T00:00:00Z`);
  d.setUTCDate(d.getUTCDate() + days);
  return d.toISOString().slice(0, 10);
}

export function formatDate(date: string, options: Intl.DateTimeFormatOptions = { weekday: "long", day: "numeric", month: "long" }): string {
  return new Date(`${date}T00:00:00Z`).toLocaleDateString("fr-FR", { ...options, timeZone: "UTC" });
}

export function nowIn(timeZone: string, at = new Date()): { date: string; minutes: number } {
  const [date = "", time = ""] = at.toLocaleString("sv-SE", { timeZone }).split(" ");
  const [h = 0, m = 0] = time.split(":").map(Number);
  return { date, minutes: h * 60 + m };
}

/** Quarts d'heure de `from` à `to`, bornes comprises. */
export function quarters(from: number, to: number): number[] {
  return Array.from({ length: Math.max(0, Math.floor((to - from) / 15) + 1) }, (_, i) => from + i * 15);
}

/** Début de la première plage libre d'au moins `duration` minutes à partir de `from`, ou null. */
export function firstFree(busy: { start: number; end: number }[], from: number, closes: number, duration: number): number | null {
  let start = Math.ceil(from / 15) * 15;
  for (const b of [...busy].sort((x, y) => x.start - y.start)) {
    if (b.end <= start) continue;
    if (b.start - start >= duration) break;
    start = b.end;
  }
  return start + duration <= closes ? start : null;
}
