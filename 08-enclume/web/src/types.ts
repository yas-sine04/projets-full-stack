export interface Account { id: number; username: string; name: string }
export type Role = "READ" | "WRITE" | "ADMIN";
export interface Repo { id: number; ownerId: number; owner: string; name: string; description: string; isPrivate: boolean; defaultBranch: string; role: Role | null }
export interface RepoSummary { owner: string; name: string; description: string; isPrivate: boolean; updatedAt: string }
export interface Member { id: number; username: string; name: string; role: Role; owner: boolean }
export interface Commit { sha: string; title: string; body: string; author: string; date: string; parents: string[] }
export interface Branches { branches: { name: string; commit: Commit; isProtected: boolean }[]; tags: string[] }
export interface Folder { sha: string; last: Commit | null; ci: string | null; entries: { name: string; path: string; type: "DIRECTORY" | "FILE" | "LINK" | "MODULE"; size: number }[]; readmeName: string | null; readmeHtml: string | null }
export interface FileView { sha: string; file: { path: string; blob: string; size: number; binary: boolean; text: string | null }; last: Commit | null; html: string | null }
export interface Blame { commits: Commit[]; lines: number[] }
export interface DiffLine { before: number; after: number; text: string }
export interface FileDiff { change: string; oldPath: string | null; newPath: string | null; added: number; removed: number; hunks: { lines: DiffLine[] }[]; omitted: string | null }
export interface Diff { files: FileDiff[]; added: number; removed: number; truncated: boolean }
export interface Changes { base: string | null; head: string; commits: Commit[]; diff: Diff }
export interface Label { id: number; name: string; tone: number }
export interface TicketRow { number: number; pull: boolean; title: string; state: string; author: string; createdAt: string; comments: number; labels: number[]; ci: string | null }
export interface TicketPage { items: TicketRow[]; more: boolean; open: number; closed: number }
export interface Entry { id: number; kind: "COMMENT" | "APPROVE" | "REQUEST_CHANGES" | "CLOSE" | "REOPEN" | "PUSH" | "MERGE"; author: string | null; body: string; html: string; sha: string | null; createdAt: string; editedAt: string | null }
export interface Ticket { number: number; pull: boolean; title: string; body: string; html: string; author: string; state: "OPEN" | "CLOSED" | "MERGED"; createdAt: string; labels: number[]; assignees: string[]; entries: Entry[]; canEdit: boolean }
export interface PipelineSummary { id: number; ref: string; sha: string; title: string; author: string | null; status: string; error: string | null; createdAt: string; finishedAt: string | null }
export interface Job { id: number; name: string; image: string; needs: string[]; status: string; detail: string | null; attempt: number; runner: string | null; startedAt: string | null; finishedAt: string | null; logSize: number }
export interface Pull {
  source: string; target: string; head: string; base: string | null; sourceExists: boolean; mergedBy: string | null; pipeline: PipelineSummary | null;
  merge: { conflicts: string[]; approvals: number; approvalsRequired: number; objections: string[]; ci: string | null; ciRequired: boolean; blockers: string[] } | null;
}
export interface Thread { id: number; path: string; oldSide: boolean; line: number | null; originalLine: number; excerpt: string; resolved: boolean; comments: { id: number; author: string; html: string; createdAt: string }[] }
export interface Notice { owner: string; repo: string; number: number; pull: boolean; title: string; summary: string; unread: boolean; updatedAt: string }

/** Ce que tous les écrans d'un dépôt reçoivent. */
export interface RepoProps { repo: Repo; account: Account | null; reloadRepo: () => void }
export const urlOf = (r: { owner: string; name: string }) => `/${r.owner}/${r.name}`;
export const apiOf = (r: { owner: string; name: string }) => `/repos/${r.owner}/${r.name}`;
export const canWrite = (r: Repo) => r.role === "WRITE" || r.role === "ADMIN";
