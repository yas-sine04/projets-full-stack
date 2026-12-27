/** Lit un presse-papiers de tableur : cellules séparées par des tabulations, guillemets autour des textes à la ligne. */
export function parseTable(text: string): string[][] {
  const rows: string[][] = [[]];
  let field = "";
  let quoted = false;
  let fresh = true;
  const source = text.replace(/\r\n?/g, "\n").replace(/\n$/, "");
  for (let i = 0; i < source.length; i++) {
    const c = source[i]!;
    if (quoted) {
      if (c !== '"') field += c;
      else if (source[i + 1] === '"') { field += '"'; i++; }
      else quoted = false;
    } else if (c === '"' && fresh && closes(source, i)) { quoted = true; fresh = false; }
    else if (c === "\t" || c === "\n") {
      rows.at(-1)!.push(field);
      if (c === "\n") rows.push([]);
      field = "";
      fresh = true;
    } else { field += c; fresh = false; }
  }
  rows.at(-1)!.push(field);
  return rows;
}

/** Un guillemet n'ouvre un champ que s'il est refermé juste avant un séparateur ; sinon, c'est du texte ordinaire. */
function closes(source: string, start: number): boolean {
  for (let i = start + 1; i < source.length; i++) {
    if (source[i] !== '"') continue;
    if (source[i + 1] === '"') { i++; continue; }
    return i + 1 === source.length || source[i + 1] === "\t" || source[i + 1] === "\n";
  }
  return false;
}

export const writeTable = (rows: string[][]) =>
  rows.map((r) => r.map((f) => (/[\t\n]/.test(f) || f.startsWith('"') ? `"${f.replaceAll('"', '""')}"` : f)).join("\t")).join("\n");
