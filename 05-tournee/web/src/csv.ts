import type { PlanContent, Solution, Stop } from "./api";
import { fromTime, letter, secondsToTime } from "./format";

/** Découpe un texte CSV : guillemets, guillemets doublés et retours à la ligne dans une cellule compris. */
export function parseRows(text: string, separator: string): string[][] {
  const rows: string[][] = [];
  let row: string[] = [];
  let cell = "";
  let quoted = false;
  for (let i = 0; i < text.length; i++) {
    const c = text[i]!;
    if (quoted) {
      if (c !== '"') cell += c;
      else if (text[i + 1] === '"') cell += text[++i];
      else quoted = false;
    } else if (c === '"' && cell === "") quoted = true;
    else if (c === separator) {
      row.push(cell);
      cell = "";
    } else if (c === "\n" || c === "\r") {
      if (c === "\r" && text[i + 1] === "\n") i++;
      rows.push([...row, cell]);
      row = [];
      cell = "";
    } else cell += c;
  }
  if (cell !== "" || row.length > 0) rows.push([...row, cell]);
  return rows.filter((r) => r.some((v) => v.trim() !== ""));
}

const plain = (s: string) => s.normalize("NFD").replace(/\p{M}/gu, "").trim().toLowerCase();
const COLUMNS: Record<string, string[]> = {
  name: ["nom", "name", "client"], lat: ["latitude", "lat"], lon: ["longitude", "lon", "lng"],
  demand: ["quantite", "demande", "colis"], service: ["duree", "service"], open: ["ouverture", "debut"], close: ["fermeture", "fin"],
};

/** Lit des livraisons. Tout ou rien : la moindre ligne fausse est signalée avec son numéro. */
export function parseStops(text: string): { stops: Stop[]; errors: string[] } {
  const content = text.replace(/^\uFEFF/, "");
  const firstLine = content.split(/\r?\n/, 1)[0] ?? "";
  const separator = [";", "\t", ","].find((s) => firstLine.includes(s)) ?? ";";
  const [header, ...rows] = parseRows(content, separator);
  if (!header) return { stops: [], errors: ["Le fichier est vide."] };
  const names = header.map(plain);
  const index = Object.fromEntries(Object.entries(COLUMNS).map(([key, aliases]) => [key, names.findIndex((n) => aliases.includes(n))]));
  const absent = [["name", "nom"], ["lat", "latitude"], ["lon", "longitude"]].filter(([key]) => index[key!]! < 0).map(([, label]) => label);
  if (absent.length) return { stops: [], errors: [`Colonne manquante : ${absent.join(", ")}.`] };

  const errors: string[] = [];
  const stops = rows.map((row, i): Stop => {
    const cell = (key: string) => (index[key]! < 0 ? "" : (row[index[key]!] ?? "").trim());
    const fail = (message: string) => {
      errors.push(`Ligne ${i + 2} : ${message}`);
      return 0;
    };
    const read = (key: string, label: string, min: number, max: number, fallback?: number, integer = true) => {
      const raw = cell(key);
      if (raw === "" && fallback !== undefined) return fallback;
      const value = Number(raw.replace(",", "."));
      return raw !== "" && value >= min && value <= max && (!integer || Number.isInteger(value)) ? value : fail(`${label} invalide (« ${raw} »).`);
    };
    const time = (key: string, label: string, fallback: number) => (cell(key) === "" ? fallback : (fromTime(cell(key)) ?? fail(`${label} invalide (« ${cell(key)} »).`)));
    const name = cell("name");
    if (!name) fail("nom manquant.");
    if (name.length > 80) fail("nom trop long.");
    const stop = {
      name, at: { lat: read("lat", "latitude", -85, 85, undefined, false), lon: read("lon", "longitude", -180, 180, undefined, false) },
      demand: read("demand", "quantité", 0, 100_000, 1), service: read("service", "durée", 0, 480, 5),
      open: time("open", "ouverture", 480), close: time("close", "fermeture", 1080),
    };
    if (stop.open > stop.close) fail("la fermeture précède l'ouverture.");
    return stop;
  });
  return errors.length ? { stops: [], errors } : { stops, errors };
}

/** Cellule pour un tableur. Un texte qui commence comme une formule est neutralisé par une apostrophe. */
export function csvCell(value: string | number): string {
  const text = typeof value === "string" && /^[=+\-@\t\r]/.test(value) ? `'${value}` : String(value);
  return /[";\r\n]/.test(text) ? `"${text.replaceAll('"', '""')}"` : text;
}

export function routeSheet(content: PlanContent, solution: Solution): string {
  const rows: (string | number)[][] = [["Tournée", "Véhicule", "Ordre", "Livraison", "Arrivée", "Début", "Départ", "Quantité"]];
  for (const route of solution.routes) {
    const who = [letter(route.vehicle), content.vehicles[route.vehicle]!.name];
    rows.push([...who, 0, "Départ du dépôt", "", "", secondsToTime(route.departure), ""]);
    route.visits.forEach((v, i) => {
      const stop = content.stops[v.stop]!;
      rows.push([...who, i + 1, stop.name, secondsToTime(v.arrival), secondsToTime(v.begin), secondsToTime(v.departure), stop.demand]);
    });
    rows.push([...who, route.visits.length + 1, "Retour au dépôt", secondsToTime(route.arrival), "", "", ""]);
  }
  return "\uFEFF" + rows.map((r) => r.map(csvCell).join(";")).join("\r\n") + "\r\n";
}
