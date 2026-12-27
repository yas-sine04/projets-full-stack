import { call, query } from "./lib";
import { type Labels } from "./format";

export interface Series { labels: Labels; points: [number, number][] }
export interface Panel { id: string; title: string; look: "LINES" | "STACK" | "STAT" | "BARS"; queries: { expr: string; legend: string }[]; unit: string; width: number; limit: number | null }
export interface Variable { name: string; label: string; metric: string | null }
export interface Dashboard { id: string; name: string; version: number; variables: Variable[]; panels: Panel[] }

export const number = (s: string) => (s === "+Inf" ? Infinity : s === "-Inf" ? -Infinity : Number(s));

export const STEPS = [15, 30, 60, 120, 300, 600, 900, 1800, 3600, 7200, 21_600, 86_400];
/** Un pas rond, qui donne environ `points` points. */
export const stepFor = (ms: number, points = 240) => STEPS.find((s) => ms / 1000 / s <= points) ?? 7 * 86_400;

const escape = (s: string) => s.replace(/[\\^$.*+?()[\]{}|]/g, "\\$&").replace(/\\/g, "\\\\").replace(/"/g, '\\"');
/** Remplace $interval et les listes de choix. Aucun choix : tout. */
export function fill(expr: string, step: number, choices: Record<string, string[]>): string {
  return expr.replace(/\$\{?(\w+)\}?/g, (all, name: string) => (name === "interval" ? `${Math.max(60, step)}s` : name in choices ? (choices[name]!.length ? choices[name]!.map(escape).join("|") : ".*") : all));
}

interface Raw { resultType: string; result: { metric: Labels; value?: [number, string]; values?: [number, string][] }[] }
const parse = (data: Raw): Series[] => {
  if (data.resultType === "scalar") { const [t, v] = data.result as unknown as [number, string]; return [{ labels: {}, points: [[t * 1000, number(v)]] }]; }
  if (data.resultType === "string") return [{ labels: { texte: (data.result as unknown as [number, string])[1] }, points: [] }];
  return data.result.map((r) => ({ labels: r.metric, points: (r.values ?? [r.value!]).map(([t, v]) => [t * 1000, number(v)]) }));
};

export async function range(expr: string, from: number, to: number, step: number, signal?: AbortSignal): Promise<Series[]> {
  return parse((await call<{ data: Raw }>("GET", `/v1/query_range${query({ query: expr, start: from / 1000, end: to / 1000, step })}`, undefined, signal)).data);
}
export async function instant(expr: string, at: number, signal?: AbortSignal): Promise<Series[]> {
  return parse((await call<{ data: Raw }>("GET", `/v1/query${query({ query: expr, time: at / 1000 })}`, undefined, signal)).data);
}
export const labelValues = async (label: string, metric?: string | null) => (await call<{ data: string[] }>("GET", `/v1/label/${encodeURIComponent(label)}/values${query({ "match[]": metric || undefined })}`)).data;
