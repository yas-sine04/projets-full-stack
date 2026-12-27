export type Unit = "" | "/s" | "percent" | "s" | "bytes";
export const UNITS: Record<Unit, string> = { "": "Aucune", "/s": "Par seconde", percent: "Pourcentage (0,05 → 5 %)", s: "Secondes", bytes: "Octets" };

const plain = (v: number, digits: number) => v.toLocaleString("fr-FR", { maximumFractionDigits: digits });
/** Trois chiffres significatifs, sans zéros inutiles. */
const short = (v: number) => { const a = Math.abs(v); return plain(v, a >= 100 || a === 0 ? 0 : a >= 10 ? 1 : a >= 1 ? 2 : a >= 0.01 ? 3 : 6); };
const scaled = (v: number, base: number, names: string[]) => { let i = 0; while (Math.abs(v) >= base * 0.9995 && i < names.length - 1) { v /= base; i++; } return `${short(v)}${names[i] ? ` ${names[i]}` : ""}`; };

export function format(v: number, unit: string): string {
  if (Number.isNaN(v)) return "indéfini";
  if (!Number.isFinite(v)) return v > 0 ? "infini" : "− infini";
  switch (unit) {
    case "percent": return `${short(v * 100)} %`;
    case "bytes": return scaled(v, 1000, ["o", "ko", "Mo", "Go", "To", "Po"]);
    case "s": {
      const a = Math.abs(v);
      return a === 0 ? "0 s" : a < 0.001 ? `${short(v * 1e6)} µs` : a < 1 ? `${short(v * 1000)} ms` : a < 120 ? `${short(v)} s` : a < 7200 ? `${short(v / 60)} min` : a < 172_800 ? `${short(v / 3600)} h` : `${short(v / 86_400)} j`;
    }
    default: return (Math.abs(v) < 10_000 ? short(v) : scaled(v, 1000, ["", "k", "M", "Md", "Bn"])) + (unit ? (unit === "/s" ? "/s" : ` ${unit}`) : "");
  }
}

/** Des graduations rondes qui couvrent [min, max]. */
export function ticks(min: number, max: number, count = 4): number[] {
  if (min === max) { const d = Math.abs(min) || 1; min -= min === 0 ? 0 : d * 0.5; max += d * 0.5; }
  const raw = (max - min) / count, power = 10 ** Math.floor(Math.log10(raw)), step = [1, 2, 2.5, 5, 10].map((m) => m * power).find((s) => s >= raw * 0.999)!;
  const out: number[] = [];
  for (let i = Math.floor(min / step + 1e-9); ; i++) { out.push(Number((i * step).toPrecision(12))); if (i * step >= max - step * 1e-9) return out; }
}

const MINUTE = 60_000, HOUR = 60 * MINUTE, DAY = 24 * HOUR;
const TIME = new Intl.DateTimeFormat("fr-FR", { hour: "2-digit", minute: "2-digit" }), DATE = new Intl.DateTimeFormat("fr-FR", { day: "numeric", month: "short" });
const FULL = new Intl.DateTimeFormat("fr-FR", { weekday: "short", day: "numeric", month: "short", hour: "2-digit", minute: "2-digit", second: "2-digit" }), MOMENT = new Intl.DateTimeFormat("fr-FR", { day: "numeric", month: "long", hour: "2-digit", minute: "2-digit" });
export const full = (t: number) => FULL.format(t);
export const moment = (t: number) => MOMENT.format(t);

/** Des heures rondes, à l'heure de la personne. */
export function timeTicks(from: number, to: number, count: number): { t: number; text: string }[] {
  const step = [1, 2, 5, 10, 15, 30, 60, 120, 180, 360, 720, 1440, 2880, 7200, 14_400, 43_200].map((m) => m * MINUTE).find((s) => (to - from) / s <= count) ?? 90 * DAY;
  const shift = new Date(from).getTimezoneOffset() * MINUTE, out = [];
  for (let t = Math.ceil((from - shift) / step) * step + shift; t <= to; t += step) out.push({ t, text: step >= DAY || (new Date(t).getHours() === 0 && new Date(t).getMinutes() === 0) ? DATE.format(t) : TIME.format(t) });
  return out;
}

export function since(ms: number): string {
  const m = Math.round(ms / MINUTE);
  return m < 1 ? "moins d'une minute" : m < 60 ? `${m} min` : m < 1440 ? `${Math.floor(m / 60)} h${m % 60 ? ` ${m % 60} min` : ""}` : `${Math.floor(m / 1440)} j${Math.floor(m / 60) % 24 ? ` ${Math.floor(m / 60) % 24} h` : ""}`;
}

export type Labels = Record<string, string>;
/** « {route} sur {instance} » avec les étiquettes de la série. */
export function legend(template: string, labels: Labels): string {
  if (template) return template.replace(/\{(\w+)\}/g, (_, n: string) => labels[n] ?? "");
  const { __name__: name = "", ...rest } = labels, list = Object.entries(rest).map(([k, v]) => `${k}=${v}`).join(", ");
  return name && list ? `${name} (${list})` : name || list || "valeur";
}
