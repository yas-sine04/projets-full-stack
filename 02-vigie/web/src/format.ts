export function percent(ratio: number | null): string {
  if (ratio === null) return "–";
  // Tronqué et non arrondi : une seule panne ne doit jamais s'afficher « 100 % ».
  const value = Math.floor(ratio * 10_000 + 1e-6) / 100;
  return `${value.toLocaleString("fr-FR", { maximumFractionDigits: 2 })} %`;
}

export const ms = (value: number) =>
  value >= 1000 ? `${(value / 1000).toLocaleString("fr-FR", { maximumFractionDigits: 1 })} s` : `${Math.round(value)} ms`;

export function duration(millis: number): string {
  const minutes = Math.floor(millis / 60_000);
  if (minutes < 1) return "moins d'une minute";
  if (minutes < 60) return `${minutes} min`;
  const hours = Math.floor(minutes / 60);
  if (hours < 48) return minutes % 60 ? `${hours} h ${minutes % 60} min` : `${hours} h`;
  return `${Math.floor(hours / 24)} jours`;
}

export const dateTime = (at: number) =>
  new Date(at).toLocaleString("fr-FR", { day: "numeric", month: "short", hour: "2-digit", minute: "2-digit" });

/** Graduations rondes de 0 jusqu'à une valeur au moins égale à max. */
export function ticks(max: number, count = 4): number[] {
  const raw = Math.max(max, 1) / count;
  const magnitude = 10 ** Math.floor(Math.log10(raw));
  const step = Math.max(1, [1, 2, 2.5, 5, 10].find((f) => f * magnitude >= raw)! * magnitude);
  return Array.from({ length: Math.ceil(Math.max(max, 1) / step) + 1 }, (_, i) => i * step);
}

/** Découpe une série en segments continus : une tranche sans mesure réussie interrompt la courbe. */
export function segments<T extends { at: number; avgMs: number | null }>(buckets: T[], stepMs: number): T[][] {
  const out: T[][] = [];
  let previous: T | undefined;
  for (const b of buckets) {
    if (b.avgMs !== null) {
      if (previous && previous.avgMs !== null && b.at - previous.at <= stepMs) out.at(-1)!.push(b);
      else out.push([b]);
    }
    previous = b;
  }
  return out;
}
