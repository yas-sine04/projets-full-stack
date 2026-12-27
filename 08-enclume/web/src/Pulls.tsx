import { type FormEvent, useState } from "react";
import { CommitList } from "./Code";
import { DiffView } from "./Diff";
import { Ago, call, ErrorText, go, Loaded, plural, Prose, query, Status, useAction, useData, useLocation, useTitle } from "./lib";
import { type Spot, spotKey } from "./spot";
import { Discussion, Side, TicketHeader, useTicket } from "./Tickets";
import { apiOf, type Branches, canWrite, type Changes, type Pull, type Repo, type RepoProps, type Thread, type Ticket, urlOf } from "./types";

export function NewPull({ repo }: RepoProps) {
  const { searchParams } = useLocation();
  const target = searchParams.get("target") ?? repo.defaultBranch;
  const source = searchParams.get("source") ?? "";
  const branches = useData<Branches>(`${apiOf(repo)}/branches`, ["code"]);
  const changes = useData<Changes>(source && source !== target ? `${apiOf(repo)}/compare${query({ target, source })}` : null, ["code"]);
  const { busy, error, run } = useAction();
  useTitle(`Nouvelle demande de fusion · ${repo.name}`);
  const names = branches.data?.branches.map((b) => b.name) ?? [];
  const choose = (values: object) => go(`${urlOf(repo)}/fusions/nouvelle${query({ source, target, ...values })}`, true);
  function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const form = new FormData(e.currentTarget);
    void run(async () => go(`${urlOf(repo)}/fusions/${(await call<{ number: number }>("POST", `${apiOf(repo)}/pulls`, { source, target, title: form.get("title"), body: form.get("body") })).number}`));
  }
  return (
    <>
      <h2>Nouvelle demande de fusion</h2>
      <div className="row">
        <label>Fusionner<select value={source} onChange={(e) => choose({ source: e.target.value })}><option value="" disabled>Choisir une branche</option>{names.filter((n) => n !== target).map((n) => <option key={n}>{n}</option>)}</select></label>
        <label>dans<select value={target} onChange={(e) => choose({ target: e.target.value })}>{names.map((n) => <option key={n}>{n}</option>)}</select></label>
      </div>
      {source && source !== target && <Loaded from={changes}>{(c) => c.commits.length === 0 ? <p className="muted">« {source} » n'apporte rien de nouveau à « {target} ».</p> : (
        <>
          <form className="stack" onSubmit={submit} key={source}>
            <label>Titre<input name="title" required maxLength={200} defaultValue={c.commits.length === 1 ? c.commits[0]!.title : ""} /></label>
            <label>Description<textarea name="body" rows={5} maxLength={50_000} defaultValue={c.commits.length === 1 ? c.commits[0]!.body : ""} /><small>« Corrige #12 » fermera le ticket 12 à la fusion.</small></label>
            <ErrorText error={error} />
            <div><button className="primary" disabled={busy}>Ouvrir la demande</button></div>
          </form>
          <h3>{plural(c.commits.length, "commit")}</h3>
          <CommitList repo={repo} commits={c.commits} />
          <DiffView diff={c.diff} />
        </>
      )}</Loaded>}
    </>
  );
}

export function PullPage({ repo, account, number, tab }: RepoProps & { number: number; tab: string }) {
  const ticket = useTicket(repo, number);
  const topics = ["code", "pipelines", `ticket:${number}`];
  const base = `${apiOf(repo)}/pulls/${number}`;
  const pull = useData<Pull>(base, topics);
  const threads = useData<Thread[]>(`${base}/threads`, topics);
  const changes = useData<Changes>(`${base}/changes`, ["code", `ticket:${number}`]);
  const reload = async () => { await Promise.all([ticket.reload(), pull.reload(), threads.reload()]); };
  const url = `${urlOf(repo)}/fusions/${number}`;
  const pending = threads.data?.filter((t) => !t.resolved) ?? [];
  if (pull.error && !pull.data) return <ErrorText error={pull.error} />;
  return <Loaded from={ticket}>{(t) => <Loaded from={pull}>{(p) => (
    <>
      <TicketHeader repo={repo} ticket={t} reload={reload}><span className="muted">{t.author} propose de fusionner <a className="tag" href={`${urlOf(repo)}/fichiers${query({ ref: p.sourceExists ? p.source : p.head })}`}>{p.source}</a> dans <a className="tag" href={`${urlOf(repo)}/fichiers${query({ ref: p.target })}`}>{p.target}</a></span></TicketHeader>
      <nav className="switch" aria-label="Demande de fusion">
        <a href={url} aria-current={tab === "" ? "page" : undefined}>Discussion</a>
        <a href={`${url}/commits`} aria-current={tab === "commits" ? "page" : undefined}>Commits{changes.data && ` (${changes.data.commits.length})`}</a>
        <a href={`${url}/changements`} aria-current={tab === "changements" ? "page" : undefined}>Changements{changes.data && ` (${changes.data.diff.files.length})`}</a>
      </nav>
      {tab === "commits" ? <Loaded from={changes}>{(c) => <CommitList repo={repo} commits={c.commits} />}</Loaded>
        : tab === "changements" ? <Loaded from={changes}>{(c) => <Review repo={repo} username={account?.username} ticket={t} changes={c} threads={threads.data ?? []} base={base} reload={reload} stale={c.head !== p.head} refresh={changes.reload} />}</Loaded>
        : (
          <div className="with-side">
            <Discussion repo={repo} username={account?.username} ticket={t} reload={reload}>
              {pending.length > 0 && <section className="stack"><h3>{plural(pending.length, "discussion à clore", "discussions à clore")} sur le code</h3>{pending.map((h) => <ThreadBox key={h.id} thread={h} base={base} canReply={Boolean(account)} canResolve={t.canEdit} reload={reload} showCode />)}</section>}
              {t.state === "OPEN" && p.merge && <MergeBox repo={repo} pull={p} base={base} reload={reload} />}
            </Discussion>
            <Side repo={repo} ticket={t} reload={reload}>
              <section><h3>Pipeline</h3>{p.pipeline ? <p><a href={`${urlOf(repo)}/pipelines/${p.pipeline.id}`}><Status value={p.pipeline.status} /></a></p> : <p className="muted">Aucun pour ce commit</p>}</section>
            </Side>
          </div>
        )}
    </>
  )}</Loaded>}</Loaded>;
}

function MergeBox({ repo, pull, base, reload }: { repo: Repo; pull: Pull; base: string; reload: () => Promise<void> }) {
  const m = pull.merge!;
  const { busy, error, run } = useAction();
  return (
    <section className={`merge ${m.blockers.length ? "blocked" : "ready"}`} aria-label="Fusion">
      <h3>{m.blockers.length ? "Pas encore prête à fusionner" : "Prête à fusionner"}</h3>
      {m.blockers.length > 0 && <ul>{m.blockers.map((b) => <li key={b}>{b}</li>)}</ul>}
      {m.conflicts.length > 0 && <p>Fichiers en conflit : {m.conflicts.map((c) => <code key={c}>{c} </code>)}<br /><span className="muted">Fusionnez « {pull.target} » dans « {pull.source} » sur votre machine, réglez les conflits, puis envoyez.</span></p>}
      {m.approvals > 0 && <p>{plural(m.approvals, "approbation")} sur le dernier commit.</p>}
      {canWrite(repo) && m.blockers.length === 0 && (
        <form className="row" onSubmit={(e) => { e.preventDefault(); const form = new FormData(e.currentTarget); void run(async () => { try { await call("POST", `${base}/merge`, { strategy: form.get("strategy"), head: pull.head, deleteSource: form.has("delete") }); } finally { await reload(); } }); }}>
          <label>Manière<select name="strategy"><option value="MERGE">Garder tous les commits</option><option value="SQUASH">Réunir en un seul commit</option></select></label>
          <label className="choice"><input type="checkbox" name="delete" defaultChecked />Supprimer la branche ensuite</label>
          <button className="primary" disabled={busy}>Fusionner</button>
        </form>
      )}
      <ErrorText error={error} />
    </section>
  );
}

function Review({ repo, username, ticket, changes, threads, base, reload, stale, refresh }: { repo: Repo; username?: string; ticket: Ticket; changes: Changes; threads: Thread[]; base: string; reload: () => Promise<void>; stale: boolean; refresh: () => Promise<void> }) {
  const [writing, setWriting] = useState<Spot>();
  const { busy, error, run } = useAction();
  const verdict = useAction();
  const placed = Map.groupBy(threads.filter((t) => t.line !== null), (t) => spotKey({ path: t.path, oldSide: t.oldSide, line: t.line! }));
  const box = (t: Thread) => <ThreadBox key={t.id} thread={t} base={base} canReply={Boolean(username)} canResolve={ticket.canEdit} reload={reload} showCode={t.line === null} />;
  return (
    <div className="stack">
      {stale && <p className="callout" role="status">De nouveaux commits sont arrivés. <button className="link" onClick={() => void refresh()}>Afficher la dernière version</button></p>}
      <DiffView diff={changes.diff} onComment={username ? setWriting : undefined}
        header={(f) => {
          const moved = threads.filter((t) => t.line === null && (t.path === f.newPath || t.path === f.oldPath));
          return moved.length > 0 && <details className="pad"><summary>{plural(moved.length, "discussion")} sur des lignes modifiées depuis</summary>{moved.map(box)}</details>;
        }}
        below={(spot) => {
          const here = placed.get(spotKey(spot));
          const form = writing && spotKey(writing) === spotKey(spot);
          return (here || form) && <>{here?.map(box)}{form && (
            <form className="stack thread" onSubmit={(e) => { e.preventDefault(); const body = new FormData(e.currentTarget).get("body"); void run(async () => { await call("POST", `${base}/threads`, { ...spot, sha: spot.oldSide ? changes.base : changes.head, body }); setWriting(undefined); await reload(); }); }}>
              <textarea name="body" aria-label={`Commentaire sur la ligne ${spot.line}`} rows={3} required maxLength={50_000} autoFocus />
              <ErrorText error={error} />
              <div className="row"><button className="primary" disabled={busy}>Commenter</button><button type="button" onClick={() => setWriting(undefined)}>Abandonner</button></div>
            </form>
          )}</>;
        }} />
      {ticket.state === "OPEN" && canWrite(repo) && username !== ticket.author && (
        <form className="stack box pad" aria-label="Donner son avis" onSubmit={(e) => {
          e.preventDefault();
          const element = e.currentTarget;
          const approve = (e.nativeEvent as SubmitEvent).submitter?.getAttribute("value") === "yes";
          const body = new FormData(element).get("body");
          void verdict.run(async () => { await call("POST", `${base}/reviews`, { approve, body, sha: changes.head }); element.reset(); await reload(); go(`${urlOf(repo)}/fusions/${ticket.number}`); });
        }}>
          <h3>Votre avis</h3>
          <label>Commentaire<textarea name="body" rows={3} maxLength={50_000} /></label>
          <ErrorText error={verdict.error} />
          <div className="row"><button className="primary" value="yes" disabled={verdict.busy || stale}>Approuver</button><button value="no" disabled={verdict.busy || stale}>Demander des corrections</button></div>
        </form>
      )}
    </div>
  );
}

function ThreadBox({ thread, base, canReply, canResolve, reload, showCode }: { thread: Thread; base: string; canReply: boolean; canResolve: boolean; reload: () => Promise<void>; showCode?: boolean }) {
  const { busy, error, run } = useAction();
  const [replying, setReplying] = useState(false);
  const comments = thread.comments.map((c) => <div key={c.id} className="reply"><p><strong>{c.author}</strong> <span className="muted"><Ago date={c.createdAt} /></span></p><Prose html={c.html} /></div>);
  return (
    <section className={`thread${thread.resolved ? " resolved" : ""}`} aria-label={`Discussion sur ${thread.path}, ligne ${thread.line ?? thread.originalLine}`}>
      {showCode && <><p className="muted"><code>{thread.path}</code>, ligne {thread.line ?? `${thread.originalLine}, modifiée depuis`}</p><pre className="block" tabIndex={0}>{thread.excerpt}</pre></>}
      {thread.resolved ? <details><summary>Discussion close ({plural(thread.comments.length, "message")})</summary>{comments}</details> : comments}
      {replying && (
        <form className="stack" onSubmit={(e) => { e.preventDefault(); const body = new FormData(e.currentTarget).get("body"); void run(async () => { await call("POST", `${base}/threads/${thread.id}/replies`, { body }); setReplying(false); await reload(); }); }}>
          <textarea name="body" aria-label="Réponse" rows={3} required maxLength={50_000} autoFocus />
          <div className="row"><button className="primary" disabled={busy}>Répondre</button><button type="button" onClick={() => setReplying(false)}>Abandonner</button></div>
        </form>
      )}
      <ErrorText error={error} />
      {!replying && <div className="row">{canReply && <button className="link" onClick={() => setReplying(true)}>Répondre</button>}{canResolve && <button className="link" disabled={busy} onClick={() => void run(async () => { await call("PUT", `${base}/threads/${thread.id}`, { resolved: !thread.resolved }); await reload(); })}>{thread.resolved ? "Rouvrir la discussion" : "Clore la discussion"}</button>}</div>}
    </section>
  );
}
