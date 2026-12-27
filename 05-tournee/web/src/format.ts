const day = new Intl.DateTimeFormat("fr-FR", { weekday: "long", day: "numeric", month: "long", year: "numeric", timeZone: "UTC" });
const number = new Intl.NumberFormat("fr-FR");
const pad = (n: number) => String(n).padStart(2, "0");

export const formatDate = (iso: string) => day.format(new Date(`${iso}T00:00:00Z`));
export const formatNumber = (n: number) => number.format(n);
/** Minutes depuis minuit vers « 08:30 », le format des champs horaires. */
export const toTime = (minutes: number) => `${pad(Math.floor(minutes / 60))}:${pad(Math.floor(minutes % 60))}`;
export const secondsToTime = (seconds: number) => toTime(Math.floor(seconds / 60));
export function fromTime(text: string): number | null {
  const match = /^(\d{1,2})[:hH](\d{2})?$/.exec(text.trim());
  if (!match) return null;
  const hours = Number(match[1]);
  const minutes = Number(match[2] ?? 0);
  return hours < 24 && minutes < 60 ? hours * 60 + minutes : null;
}
export const kilometers = (meters: number) => `${number.format(Math.round(meters / 100) / 10)} km`;
export function duration(seconds: number): string {
  const minutes = Math.round(seconds / 60);
  return minutes < 60 ? `${minutes} min` : `${Math.floor(minutes / 60)} h ${pad(minutes % 60)}`;
}
/** A, B, C… : lettre du véhicule, reprise sur la carte pour ne pas dépendre de la couleur seule. */
export const letter = (vehicle: number) => String.fromCharCode(65 + vehicle);
export const plural = (n: number, one: string, many = `${one}s`) => `${number.format(n)} ${n > 1 ? many : one}`;
