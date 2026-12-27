/** Toutes les heures sont montrées dans le fuseau du réseau, où que soit la personne. */
export function clock(zone: string) {
  const hour = new Intl.DateTimeFormat("fr-FR", { timeZone: zone, hour: "2-digit", minute: "2-digit" });
  const day = new Intl.DateTimeFormat("fr-FR", { timeZone: zone, weekday: "long", day: "numeric", month: "long" });
  const local = new Intl.DateTimeFormat("sv-SE", { timeZone: zone, dateStyle: "short", timeStyle: "short" });
  return {
    hour: (seconds: number) => hour.format(seconds * 1000),
    day: (seconds: number) => day.format(seconds * 1000),
    /** « 2026-03-29T08:15 », comme dans un champ de saisie. */
    local: (seconds: number) => local.format(seconds * 1000).replace(" ", "T"),
  };
}
export type Clock = ReturnType<typeof clock>;

export function duration(seconds: number): string {
  const minutes = Math.max(1, Math.round(seconds / 60));
  return minutes < 60 ? `${minutes} min` : `${Math.floor(minutes / 60)} h ${String(minutes % 60).padStart(2, "0")}`;
}
/** Durée entre deux heures affichées : 08:00 → 08:28 fait 28 min, quelles que soient les secondes. */
export const between = (start: number, end: number) => duration((Math.floor(end / 60) - Math.floor(start / 60)) * 60);
export const now = () => Math.floor(Date.now() / 1000);
/** Une date sans heure : la même partout. */
export const dayName = (date: string) => new Intl.DateTimeFormat("fr-FR", { timeZone: "UTC", weekday: "long", day: "numeric", month: "long" }).format(new Date(date));
