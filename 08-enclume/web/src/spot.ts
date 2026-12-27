import type { DiffLine, FileDiff } from "./types";

export interface Spot { path: string; oldSide: boolean; line: number }
export const spotKey = (s: Spot) => `${s.oldSide ? "-" : "+"}${s.line}:${s.path}`;

/** Une ligne supprimée se commente dans l'ancienne version, les autres dans la nouvelle. */
export function spotOf(file: FileDiff, line: DiffLine): Spot {
  return line.after === 0 ? { path: file.oldPath!, oldSide: true, line: line.before } : { path: file.newPath!, oldSide: false, line: line.after };
}
