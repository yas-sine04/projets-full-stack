import type { Job } from "./types";

/** Range les travaux par étape : chacun vient juste après le plus tardif de ceux qu'il attend. */
export function stages(jobs: Job[]): Job[][] {
  const depth = new Map<string, number>();
  const known = new Map(jobs.map((j) => [j.name, j]));
  const find = (job: Job): number => {
    const seen = depth.get(job.name);
    if (seen !== undefined) return seen;
    const value = job.needs.length === 0 ? 0 : 1 + Math.max(...job.needs.map((n) => find(known.get(n)!)));
    depth.set(job.name, value);
    return value;
  };
  const result: Job[][] = [];
  for (const job of jobs) (result[find(job)] ??= []).push(job);
  return result;
}

export function duration(from: string | null, to: string | null, now = Date.now()): string {
  if (!from) return "";
  const seconds = Math.max(0, Math.round(((to ? new Date(to).getTime() : now) - new Date(from).getTime()) / 1000));
  return seconds < 60 ? `${seconds} s` : seconds < 3600 ? `${Math.floor(seconds / 60)} min ${seconds % 60} s` : `${Math.floor(seconds / 3600)} h ${Math.floor((seconds % 3600) / 60)} min`;
}

/** Rend un journal de terminal lisible : couleurs retirées, et une ligne réécrite sur place ne garde que son dernier état. */
export const cleanLog = (text: string) =>
  text.replace(/\x1b\[[0-9;?]*[A-Za-z]|\x1b\][^\x07]*\x07/g, "").replace(/\r\n/g, "\n").replace(/[^\n]*\r(?=[^\n])/g, "");

export const refName = (ref: string) => ref.replace(/^refs\/(heads|tags)\//, "");
