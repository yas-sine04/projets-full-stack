import type { Station } from "./types";

/** « Hôtel-de-Ville » et « hotel de ville » se valent. */
export const plain = (text: string) => text.normalize("NFD").replace(/\p{M}/gu, "").toLowerCase().replace(/œ/g, "oe").replace(/[^a-z0-9]+/g, " ").trim();

/** Arrêts dont chaque mot tapé commence un mot du nom ou de la commune. Les mieux desservis d'abord. */
export function findStations(stations: Station[], text: string, limit = 8): Station[] {
  const words = plain(text).split(" ").filter(Boolean);
  if (words.length === 0) return [];
  const start = words.join(" ");
  const scored: { station: Station; score: number }[] = [];
  for (const station of stations) {
    const name = ` ${plain(station.name)}`;
    const all = `${name} ${plain(station.town)}`;
    if (!words.every((w) => all.includes(` ${w}`))) continue;
    scored.push({ station, score: (name === ` ${start}` ? 2000 : name.startsWith(` ${start}`) ? 1000 : 0) + (words.every((w) => name.includes(` ${w}`)) ? 500 : 0) + Math.min(400, station.lines.length * 10) });
  }
  return scored.sort((a, b) => b.score - a.score || a.station.name.localeCompare(b.station.name, "fr")).slice(0, limit).map((s) => s.station);
}
