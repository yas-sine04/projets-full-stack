import { type FormEvent, useMemo } from "react";
import { DiffView } from "./Diff";
import { highlightLines, languageOf } from "./highlight";
import { Ago, call, CopyButton, ErrorText, go, Loaded, plural, Prose, query, short, Status, useAction, useData, useLocation, useTitle } from "./lib";
import { apiOf, type Blame, type Branches, canWrite, type Commit, type Diff, type FileView, type Folder, type Repo, type RepoProps, urlOf } from "./types";

const link = (repo: Repo, page: string, values: Record<string, string | undefined>) => `${urlOf(repo)}/${page}${query(values)}`;
const parentOf = (path: string) => (path.includes("/") ? path.slice(0, path.lastIndexOf("/")) : "");
export const sizeOf = (bytes: number) => bytes < 1024 ? `${bytes} o` : bytes < 1_048_576 ? `${(bytes / 1024).toLocaleString("fr-FR", { maximumFractionDigits: 1 })} Kio` : `${(bytes / 1_048_576).toLocaleString("fr-FR", { maximumFractionDigits: 1 })} Mio`;

function useAt(repo: Repo) {
  const { searchParams } = useLocation();
  return { ref: searchParams.get("ref") ?? repo.defaultBranch, path: searchParams.get("path") ?? "" };
}

function RefPicker({ repo, value, onPick }: { repo: Repo; value: string; onPick: (ref: string) => void }) {
  const { data } = useData<Branches>(`${apiOf(repo)}/branches`, ["code"]);
  const names = data?.branches.map((b) => b.name) ?? [];
  const other = data && !names.includes(value) && !data.tags.includes(value);
  return (
    <select aria-label="Branche ou étiquette" value={value} onChange={(e) => onPick(e.target.value)}>
      {(!data || other) && <option value={value}>{/^[0-9a-f]{40}$/.test(value) ? short(value) : value}</option>}
      <optgroup label="Branches">{names.map((n) => <option key={n}>{n}</option>)}</optgroup>
      {data && data.tags.length > 0 && <optgroup label="Étiquettes">{data.tags.map((n) => <option key={n}>{n}</option>)}</optgroup>}
    </select>
  );
}

function Crumbs({ repo, at, path }: { repo: Repo; at: string; path: string }) {
  const parts = path ? path.split("/") : [];
  return (
    <nav aria-label="Emplacement" className="crumbs">
      <a href={link(repo, "fichiers", { ref: at })}>{repo.name}</a>
      {parts.map((part, i) => <span key={i}> / {i === parts.length - 1 ? <strong>{part}</strong> : <a href={link(repo, "fichiers", { ref: at, path: parts.slice(0, i + 1).join("/") })}>{part}</a>}</span>)}
    </nav>
  );
}

function LastCommit({ repo, commit, ci, history }: { repo: Repo; commit: Commit; ci?: string | null; history: string }) {
  return (
    <div className="last-commit">
      <p><a className="strong" href={`${urlOf(repo)}/commit/${commit.sha}`}>{commit.title}</a> <span className="muted">{commit.author}, <Ago date={commit.date} /></span></p>
      {ci && <Status value={ci} />}
      <a href={history}>Historique</a>
    </div>
  );
}

export function CodePage({ repo, account }: RepoProps) {
  const { ref, path } = useAt(repo);
  const branches = useData<Branches>(`${apiOf(repo)}/branches`, ["code"]);
  const empty = branches.data?.branches.length === 0;
  const folder = useData<Folder>(branches.data && !empty ? `${apiOf(repo)}/tree${query({ ref, path })}` : null, ["code", "pipelines"]);
  useTitle(path ? `${path} · ${repo.owner}/${repo.name}` : `${repo.owner}/${repo.name}`);
  const clone = `${location.origin}/git/${repo.owner}/${repo.name}.git`;
  if (branches.error) return <ErrorText error={branches.error} />;
  if (empty) return <EmptyRepo repo={repo} clone={clone} username={account?.username} />;
  return (
    <>
      <div className="tools">
        <RefPicker repo={repo} value={ref} onPick={(next) => go(link(repo, "fichiers", { ref: next, path }))} />
        <Crumbs repo={repo} at={ref} path={path} />
        <form role="search" className="row push" onSubmit={(e) => { e.preventDefault(); go(link(repo, "recherche", { ref, q: String(new FormData(e.currentTarget).get("q")) })); }}>
          <input name="q" type="search" minLength={2} required aria-label="Chercher dans le code" placeholder="Chercher dans le code" /><button>Chercher</button>
        </form>
        {canWrite(repo) && <a className="button" href={link(repo, "modifier", { ref, path: path ? `${path}/` : undefined, nouveau: "1" })}>Ajouter un fichier</a>}
      </div>
      <Loaded from={folder}>{(f) => (
        <>
          <section className="box">
            {f.last && <LastCommit repo={repo} commit={f.last} ci={path ? null : f.ci} history={link(repo, "commits", { ref, path })} />}
            <ul className="files">
              {path && <li><a href={link(repo, "fichiers", { ref, path: parentOf(path) })}>Dossier parent</a></li>}
              {f.entries.map((e) => (
                <li key={e.name}>
                  {e.type === "MODULE" ? <span>{e.name}</span> : <a className={e.type.toLowerCase()} href={link(repo, e.type === "DIRECTORY" ? "fichiers" : "fichier", { ref, path: e.path })}>{e.name}{e.type === "DIRECTORY" ? "/" : ""}</a>}
                  <span className="muted">{e.type === "FILE" ? sizeOf(e.size) : e.type === "LINK" ? "lien" : e.type === "MODULE" ? "sous-module" : ""}</span>
                </li>
              ))}
            </ul>
          </section>
          {!path && <details className="clone"><summary>Cloner ce dépôt</summary><div className="row"><code>git clone {clone}</code><CopyButton text={`git clone ${clone}`} /></div><p className="muted">Git demandera votre identifiant, puis un <a href="/reglages">jeton d'accès</a> comme mot de passe.</p></details>}
          {f.readmeHtml !== null && <section className="box pad"><Prose html={f.readmeHtml} /></section>}
        </>
      )}</Loaded>
    </>
  );
}

function EmptyRepo({ repo, clone, username }: { repo: Repo; clone: string; username?: string }) {
  const commands = `git remote add origin ${clone}\ngit push -u origin HEAD:${repo.defaultBranch}`;
  return (
    <section className="page narrow">
      <h2>Ce dépôt est vide</h2>
      {canWrite(repo) ? (
        <>
          <p>Depuis un projet déjà suivi par Git :</p>
          <pre className="block" tabIndex={0}>{commands}</pre>
          <div className="row"><CopyButton text={commands} /></div>
          <p className="muted">Identifiant : {username}. Mot de passe : un <a href="/reglages">jeton d'accès</a>.</p>
          <p>Ou <a href={link(repo, "modifier", { ref: repo.defaultBranch, path: "LISEZMOI.md", nouveau: "1" })}>écrivez un premier fichier ici</a>.</p>
        </>
      ) : <p className="muted">Personne n'y a encore envoyé de code.</p>}
    </section>
  );
}

export function CodeLines({ text, path, blame, repo }: { text: string; path: string; blame?: Blame; repo: Repo }) {
  const lines = useMemo(() => highlightLines(text.endsWith("\n") ? text.slice(0, -1) : text, languageOf(path)), [text, path]);
  const target = Number(/^#L(\d+)$/.exec(useLocation().hash)?.[1]);
  return (
    <div className="code" role="region" aria-label={`Contenu de ${path}`} tabIndex={0}>
      <table><tbody>{lines.map((html, i) => {
        const commit = blame && blame.commits[blame.lines[i]!];
        const first = commit && blame.lines[i] !== blame.lines[i - 1];
        return (
          <tr key={i} id={`L${i + 1}`} className={i + 1 === target ? "target" : ""}>
            {blame && <td className={`blame${first ? " first" : ""}`}>{first && commit && <a href={`${urlOf(repo)}/commit/${commit.sha}`} title={commit.title}>{commit.author}, <Ago date={commit.date} /></a>}</td>}
            <td className="number"><a href={`#L${i + 1}`} aria-label={`Ligne ${i + 1}`}>{i + 1}</a></td>
            <td><code dangerouslySetInnerHTML={{ __html: html || " " }} /></td>
          </tr>
        );
      })}</tbody></table>
    </div>
  );
}

export function FilePage({ repo }: RepoProps) {
  const { ref, path } = useAt(repo);
  const { searchParams, hash } = useLocation();
  const mode = searchParams.get("vue") ?? (hash ? "code" : "");
  const view = useData<FileView>(`${apiOf(repo)}/file${query({ ref, path })}`, ["code"]);
  const blame = useData<Blame>(mode === "auteurs" ? `${apiOf(repo)}/blame${query({ ref, path })}` : null);
  useTitle(`${path} · ${repo.name}`);
  const raw = `/api${apiOf(repo)}/raw${query({ ref, path })}`;
  const tab = (value: string, label: string) => <a href={link(repo, "fichier", { ref, path, vue: value })} aria-current={shown(view.data) === value ? "page" : undefined}>{label}</a>;
  const shown = (v?: FileView) => mode || (v?.html ? "texte" : "code");
  return (
    <>
      <div className="tools"><RefPicker repo={repo} value={ref} onPick={(next) => go(link(repo, "fichier", { ref: next, path }))} /><Crumbs repo={repo} at={ref} path={path} /></div>
      <Loaded from={view}>{(v) => (
        <section className="box">
          {v.last && <LastCommit repo={repo} commit={v.last} history={link(repo, "commits", { ref, path })} />}
          <div className="file-bar">
            {v.file.text !== null && <nav aria-label="Affichage" className="switch">{v.html && tab("texte", "Texte")}{tab("code", "Code")}{tab("auteurs", "Auteurs")}</nav>}
            <span className="muted">{sizeOf(v.file.size)}</span>
            <a className="push" href={raw} download={path.split("/").at(-1)}>Télécharger</a>
            {canWrite(repo) && v.file.text !== null && !/^[0-9a-f]{40}$/.test(ref) && <a href={link(repo, "modifier", { ref, path })}>Modifier</a>}
          </div>
          {v.file.text === null ? (/\.(png|jpe?g|gif|webp)$/i.test(path) ? <img className="preview" src={raw} alt={path} /> : <p className="pad muted">Ce fichier ne peut pas être affiché ici.</p>)
            : shown(v) === "texte" && v.html !== null ? <div className="pad"><Prose html={v.html} /></div>
            : shown(v) === "auteurs" ? <Loaded from={blame}>{(b) => <CodeLines repo={repo} text={v.file.text!} path={path} blame={b} />}</Loaded>
            : <CodeLines repo={repo} text={v.file.text} path={path} />}
        </section>
      )}</Loaded>
    </>
  );
}

export function EditPage({ repo }: RepoProps) {
  const { ref, path } = useAt(repo);
  const creating = useLocation().searchParams.has("nouveau");
  const view = useData<FileView>(creating ? null : `${apiOf(repo)}/file${query({ ref, path })}`);
  const { data: branches } = useData<Branches>(`${apiOf(repo)}/branches`);
  useTitle(creating ? "Nouveau fichier" : `Modifier ${path}`);
  if (!branches || (!creating && !view.data)) return <Loaded from={view}>{() => null}</Loaded>;
  const first = branches.branches.length === 0;
  const guarded = branches.branches.some((b) => b.name === ref && b.isProtected);
  return <Editor repo={repo} branch={ref} path={path} view={view.data} guarded={guarded} first={first} />;
}

function Editor({ repo, branch, path, view, guarded, first }: { repo: Repo; branch: string; path: string; view?: FileView; guarded: boolean; first: boolean }) {
  const { busy, error, run } = useAction();
  function save(form: FormData, text: string | null) {
    const newBranch = String(form.get("newBranch") ?? "").trim();
    const target = view ? path : String(form.get("path")).trim();
    void run(async () => {
      const saved = await call<{ branch: string }>("POST", `${apiOf(repo)}/files`, { branch, newBranch: newBranch || null, path: target, blob: view?.file.blob ?? null, text, message: String(form.get("message")).trim() || `${text === null ? "Supprime" : view ? "Modifie" : "Ajoute"} ${target}` });
      if (newBranch) go(`${urlOf(repo)}/fusions/nouvelle${query({ source: saved.branch, target: branch })}`);
      else go(text === null ? link(repo, "fichiers", { ref: saved.branch }) : link(repo, "fichier", { ref: saved.branch, path: target }));
    });
  }
  return (
    <form className="stack" onSubmit={(e: FormEvent<HTMLFormElement>) => { e.preventDefault(); const form = new FormData(e.currentTarget); save(form, String(form.get("text")).replace(/\r\n/g, "\n")); }}>
      <h2>{view ? path : "Nouveau fichier"}</h2>
      {!view && <label>Chemin<input name="path" required defaultValue={path} maxLength={500} placeholder="dossier/fichier.txt" /></label>}
      <label>Contenu<textarea name="text" className="mono" rows={22} spellCheck={false} defaultValue={view?.file.text ?? ""} /></label>
      <div className="two">
        <label>Description de la modification<input name="message" maxLength={200} placeholder={`${view ? "Modifie" : "Ajoute"} ${path.split("/").at(-1) || "un fichier"}`} /></label>
        {!first && <label>{guarded ? "Nouvelle branche" : "Nouvelle branche (facultatif)"}<input name="newBranch" required={guarded} maxLength={200} autoComplete="off" /><small>{guarded ? `« ${branch} » est protégée : la modification passera par une demande de fusion.` : `Vide : enregistre directement sur « ${branch} ».`}</small></label>}
      </div>
      <ErrorText error={error} />
      <div className="row">
        <button className="primary" disabled={busy}>Enregistrer</button>
        <a className="button" href={view ? link(repo, "fichier", { ref: branch, path }) : urlOf(repo)}>Abandonner</a>
        {view && <button type="button" className="danger push" disabled={busy} onClick={(e) => { const form = e.currentTarget.form!; if (form.reportValidity() && confirm(`Supprimer ${path} ? Il restera dans l'historique.`)) save(new FormData(form), null); }}>Supprimer le fichier</button>}
      </div>
    </form>
  );
}

export function CommitList({ repo, commits }: { repo: Repo; commits: Commit[] }) {
  return <ul className="list box">{commits.map((c) => (
    <li key={c.sha}><div><a className="strong" href={`${urlOf(repo)}/commit/${c.sha}`}>{c.title}</a><p className="muted">{c.author}, <Ago date={c.date} /></p></div><code>{short(c.sha)}</code></li>
  ))}</ul>;
}

export function CommitsPage({ repo }: RepoProps) {
  const { ref, path } = useAt(repo);
  const skip = Number(useLocation().searchParams.get("depuis") ?? 0);
  const commits = useData<Commit[]>(`${apiOf(repo)}/commits${query({ ref, path, skip })}`, ["code"]);
  useTitle(`Historique · ${repo.name}`);
  return (
    <>
      <div className="tools"><RefPicker repo={repo} value={ref} onPick={(next) => go(link(repo, "commits", { ref: next, path }))} /><h2>Historique{path && <> de <code>{path}</code></>}</h2></div>
      <Loaded from={commits}>{(list) => (
        <>
          {list.length === 0 ? <p className="muted">Rien de plus ancien.</p> : <CommitList repo={repo} commits={list} />}
          <div className="row">{skip > 0 && <a className="button" href={link(repo, "commits", { ref, path, depuis: String(Math.max(0, skip - 30)) })}>Plus récents</a>}{list.length === 30 && <a className="button" href={link(repo, "commits", { ref, path, depuis: String(skip + 30) })}>Plus anciens</a>}</div>
        </>
      )}</Loaded>
    </>
  );
}

export function CommitPage({ repo, sha }: RepoProps & { sha: string }) {
  const view = useData<{ commit: Commit; ci: string | null; diff: Diff }>(`${apiOf(repo)}/commits/${sha}`, ["pipelines"]);
  useTitle(`${view.data?.commit.title ?? "Commit"} · ${repo.name}`);
  return <Loaded from={view}>{({ commit, ci, diff }) => (
    <>
      <div className="title-row"><h2>{commit.title}</h2>{ci && <Status value={ci} />}</div>
      {commit.body && <pre className="message">{commit.body}</pre>}
      <p className="muted">{commit.author}, <Ago date={commit.date} />. Commit <code>{short(commit.sha)}</code>{commit.parents.length > 0 && <>, à la suite de {commit.parents.map((p, i) => <span key={p}>{i > 0 && " et "}<a href={`${urlOf(repo)}/commit/${p}`}><code>{short(p)}</code></a></span>)}</>}. <a href={link(repo, "fichiers", { ref: commit.sha })}>Voir les fichiers à ce moment</a></p>
      <DiffView diff={diff} />
    </>
  )}</Loaded>;
}

export function BranchesPage({ repo }: RepoProps) {
  const branches = useData<Branches>(`${apiOf(repo)}/branches`, ["code"]);
  const { busy, error, run } = useAction();
  useTitle(`Branches · ${repo.name}`);
  return (
    <>
      <h2>Branches</h2>
      <ErrorText error={error} />
      <Loaded from={branches}>{(b) => (
        <>
          <ul className="list box">{b.branches.map(({ name, commit, isProtected }) => (
            <li key={name}>
              <div><a className="strong" href={link(repo, "fichiers", { ref: name })}>{name}</a>{name === repo.defaultBranch && <span className="tag">Par défaut</span>}{isProtected && <span className="tag">Protégée</span>}<p className="muted">{commit.title}, <Ago date={commit.date} /></p></div>
              {canWrite(repo) && name !== repo.defaultBranch && (
                <div className="row">
                  <a className="button" href={`${urlOf(repo)}/fusions/nouvelle${query({ source: name })}`}>Demander la fusion</a>
                  {!isProtected && <button className="danger" disabled={busy} aria-label={`Supprimer ${name}`} onClick={() => { if (confirm(`Supprimer la branche « ${name} » ?`)) void run(async () => { await call("DELETE", `${apiOf(repo)}/branches${query({ branch: name })}`); await branches.reload(); }); }}>Supprimer</button>}
                </div>
              )}
            </li>
          ))}</ul>
          {b.tags.length > 0 && <><h2>Étiquettes</h2><p className="row">{b.tags.map((t) => <a key={t} className="tag" href={link(repo, "fichiers", { ref: t })}>{t}</a>)}</p></>}
        </>
      )}</Loaded>
    </>
  );
}

export function SearchPage({ repo }: RepoProps) {
  const { ref } = useAt(repo);
  const q = useLocation().searchParams.get("q") ?? "";
  const hits = useData<{ hits: { path: string; line: number; text: string }[]; complete: boolean }>(`${apiOf(repo)}/search${query({ ref, q })}`);
  useTitle(`${q} · ${repo.name}`);
  return (
    <>
      <form role="search" className="row" onSubmit={(e) => { e.preventDefault(); go(link(repo, "recherche", { ref, q: String(new FormData(e.currentTarget).get("q")) })); }}>
        <input name="q" type="search" key={q} defaultValue={q} required minLength={2} aria-label="Chercher dans le code" /><button>Chercher</button><span className="muted">dans {ref}</span>
      </form>
      <Loaded from={hits}>{(r) => (
        <>
          <p role="status">{r.hits.length === 0 ? "Aucune ligne ne contient ce texte." : `${plural(r.hits.length, "ligne trouvée", "lignes trouvées")}${r.complete ? "" : ", recherche arrêtée avant la fin : précisez le texte"}`}</p>
          {[...Map.groupBy(r.hits, (h) => h.path)].map(([path, lines]) => (
            <section className="box" key={path}><h3 className="file-name"><a href={link(repo, "fichier", { ref, path })}>{path}</a></h3>
              <ul className="hits">{lines.map((h) => <li key={h.line}><a href={`${link(repo, "fichier", { ref, path, vue: "code" })}#L${h.line}`}><span className="number">{h.line}</span><code>{h.text}</code></a></li>)}</ul>
            </section>
          ))}
        </>
      )}</Loaded>
    </>
  );
}
