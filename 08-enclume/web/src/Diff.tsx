import { Fragment, type ReactNode, useMemo } from "react";
import { highlightLines, languageOf } from "./highlight";
import { plural } from "./lib";
import { type Spot, spotOf } from "./spot";
import type { Diff, FileDiff } from "./types";

const CHANGE: Record<string, string> = { ADD: "Nouveau", DELETE: "Supprimé", RENAME: "Renommé", COPY: "Copié" };

export function DiffView({ diff, onComment, below, header }: {
  diff: Diff;
  onComment?: (spot: Spot) => void;
  /** Ce qui s'affiche sous une ligne : discussions, formulaire. */
  below?: (spot: Spot) => ReactNode;
  header?: (file: FileDiff) => ReactNode;
}) {
  return (
    <div className="diff">
      <p className="muted">{plural(diff.files.length, "fichier")} : <span className="added">{plural(diff.added, "ligne ajoutée", "lignes ajoutées")}</span>, <span className="removed">{plural(diff.removed, "supprimée")}</span>{diff.truncated && ". Seuls les 300 premiers fichiers sont affichés"}</p>
      {diff.files.map((f) => <FileBlock key={`${f.oldPath} ${f.newPath}`} file={f} onComment={onComment} below={below} header={header} />)}
    </div>
  );
}

function FileBlock({ file, onComment, below, header }: { file: FileDiff } & Omit<Parameters<typeof DiffView>[0], "diff">) {
  const path = file.newPath ?? file.oldPath!;
  // Colorié d'un bloc puis redécoupé : les commentaires et chaînes sur plusieurs lignes restent justes à l'intérieur.
  const colored = useMemo(() => file.hunks.map((h) => highlightLines(h.lines.map((l) => l.text).join("\n"), languageOf(path))), [file, path]);
  return (
    <details className="box file" open>
      <summary><code className="strong">{file.change === "RENAME" ? `${file.oldPath} → ${file.newPath}` : path}</code>{CHANGE[file.change] && <span className="tag">{CHANGE[file.change]}</span>}<span className="push"><span className="added">+{file.added}</span> <span className="removed">−{file.removed}</span></span></summary>
      {header?.(file)}
      {file.omitted ? <p className="pad muted">{file.omitted}</p> : file.hunks.length === 0 ? <p className="pad muted">Contenu inchangé.</p> : (
        <div className="code">
          <table>
            <thead className="hidden"><tr><th>Avant</th><th>Après</th><th>Contenu</th></tr></thead>
            {file.hunks.map((hunk, h) => (
              <tbody key={h}>{hunk.lines.map((line, i) => {
                const spot = spotOf(file, line);
                const kind = line.before === 0 ? "add" : line.after === 0 ? "del" : "";
                const extra = below?.(spot);
                return (
                  <Fragment key={i}>
                    <tr className={kind}>
                      <td className="number">{line.before || ""}</td>
                      <td className="number">{line.after || ""}</td>
                      <td>
                        {onComment && <button className="comment-line" aria-label={`Commenter la ligne ${spot.line}${spot.oldSide ? " supprimée" : ""} de ${spot.path}`} onClick={() => onComment(spot)}>+</button>}
                        <span className="sign">{kind === "add" ? "+" : kind === "del" ? "−" : " "}</span><code dangerouslySetInnerHTML={{ __html: colored[h]![i]! }} />
                      </td>
                    </tr>
                    {extra && <tr className="inline"><td colSpan={3}>{extra}</td></tr>}
                  </Fragment>
                );
              })}</tbody>
            ))}
          </table>
        </div>
      )}
    </details>
  );
}
