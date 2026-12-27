import { useCallback, useEffect, useRef, useState } from "react";
import { Ago, call, ErrorText, Loaded, query, short, Status, useAction, useData, useLive, useLocation, useTitle } from "./lib";
import { cleanLog, duration, refName, stages } from "./pipeline";
import { apiOf, canWrite, type Job, type PipelineSummary, type Repo, type RepoProps, urlOf } from "./types";

const EXAMPLE = `image: alpine:3
jobs:
  tests:
    script:
      - echo "Bonjour depuis $ENCLUME_REPO"
  paquet:
    needs: tests
    script: tar -czf /tmp/projet.tar.gz .`;

export function PipelineList({ repo }: RepoProps) {
  const before = useLocation().searchParams.get("avant");
  const pipelines = useData<PipelineSummary[]>(`${apiOf(repo)}/pipelines${query({ before })}`, ["pipelines"]);
  useTitle(`Pipelines · ${repo.name}`);
  return (
    <>
      <h2>Pipelines</h2>
      <Loaded from={pipelines}>{(list) => list.length === 0 ? (
        <div className="stack"><p>Ajoutez un fichier <code>.enclume.yml</code> à la racine du dépôt : chaque envoi lancera ses travaux.</p><pre className="block" tabIndex={0}>{EXAMPLE}</pre>{canWrite(repo) && <p><a href={`${urlOf(repo)}/modifier${query({ ref: repo.defaultBranch, path: ".enclume.yml", nouveau: "1" })}`}>Créer ce fichier</a></p>}</div>
      ) : (
        <>
          <ul className="list box">{list.map((p) => (
            <li key={p.id}><div><a className="strong" href={`${urlOf(repo)}/pipelines/${p.id}`}>{p.title}</a><p className="muted">{refName(p.ref)}, {p.author ?? "auteur inconnu"}, <Ago date={p.createdAt} />{p.finishedAt && !p.error && `, en ${duration(p.createdAt, p.finishedAt)}`}</p></div><Status value={p.status} /></li>
          ))}</ul>
          {list.length === 30 && <a className="button" href={`${urlOf(repo)}/pipelines${query({ avant: list.at(-1)!.id })}`}>Plus anciens</a>}
        </>
      )}</Loaded>
    </>
  );
}

function useNow(active: boolean) {
  const [now, setNow] = useState(Date.now);
  useEffect(() => {
    if (!active) return;
    const timer = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(timer);
  }, [active]);
  return now;
}

export function PipelinePage({ repo, id }: RepoProps & { id: number }) {
  const view = useData<{ pipeline: PipelineSummary; jobs: Job[] }>(`${apiOf(repo)}/pipelines/${id}`, [`pipeline:${id}`]);
  const { busy, error, run } = useAction();
  const { searchParams, pathname } = useLocation();
  const active = view.data?.pipeline.finishedAt === null;
  const now = useNow(active);
  useTitle(`Pipeline ${id} · ${repo.name}`);
  const act = (action: string) => void run(async () => { await call("POST", `${apiOf(repo)}/pipelines/${id}/${action}`); await view.reload(); });
  return <Loaded from={view}>{({ pipeline: p, jobs }) => {
    const asked = jobs.find((j) => String(j.id) === searchParams.get("travail"));
    // Sans choix, montre ce qui intéresse le plus : l'échec, sinon ce qui tourne.
    const job = asked ?? jobs.find((j) => j.status === "FAILED") ?? jobs.findLast((j) => j.status === "RUNNING") ?? jobs.findLast((j) => j.startedAt) ?? jobs[0];
    return (
      <>
        <div className="title-row"><h2>{p.title}</h2><Status value={p.status} />{canWrite(repo) && jobs.length > 0 && (active ? <button disabled={busy} onClick={() => act("cancel")}>Annuler le pipeline</button> : p.status !== "SUCCESS" && <button disabled={busy} onClick={() => act("retry")}>Relancer ce qui a échoué</button>)}</div>
        <p className="muted">{refName(p.ref)}, commit <a href={`${urlOf(repo)}/commit/${p.sha}`}><code>{short(p.sha)}</code></a>, {p.author ?? "auteur inconnu"}, <Ago date={p.createdAt} /></p>
        <ErrorText error={error} />
        {p.error && <p className="error">{p.error}</p>}
        {jobs.length > 0 && <ol className="stages">{stages(jobs).map((stage, i) => (
          <li key={i}>{stage.map((j) => (
            <a key={j.id} href={`${pathname}?travail=${j.id}`} aria-current={j.id === job?.id ? "true" : undefined} className="job"><strong>{j.name}</strong><Status value={j.status} /><span className="muted">{duration(j.startedAt, j.finishedAt, now)}</span></a>
          ))}</li>
        ))}</ol>}
        {job && <section className="box"><header className="file-bar"><h3>{job.name}</h3><span className="muted">{job.image}{job.runner && `, exécuteur ${job.runner}`}{job.attempt > 1 && `, essai ${job.attempt}`}</span></header>{job.detail && <p className={job.status === "FAILED" ? "error" : "callout"}>{job.detail}</p>}<JobLog key={job.id} repo={repo} job={job} /></section>}
      </>
    );
  }}</Loaded>;
}

const WAITING: Record<string, string> = { WAITING: "Ce travail attend la fin d'un autre.", READY: "En attente d'un exécuteur disponible.", SKIPPED: "Pas lancé : un travail attendu n'a pas réussi." };

function JobLog({ repo, job }: { repo: Repo; job: Job }) {
  const [text, setText] = useState("");
  const state = useRef({ attempt: 0, size: 0, busy: false, again: false });
  const box = useRef<HTMLPreElement>(null);
  const follow = useRef(true);
  const load = useCallback(async () => {
    const s = state.current;
    if (s.busy) { s.again = true; return; }
    s.busy = true;
    try {
      do {
        s.again = false;
        const log = await call<{ attempt: number; from: number; text: string; size: number }>("GET", `${apiOf(repo)}/jobs/${job.id}/log?from=${s.size}`);
        if (log.attempt !== s.attempt && s.size > 0) {
          // Nouvel essai : le journal repart de zéro.
          Object.assign(s, { attempt: log.attempt, size: 0, again: true });
          setText("");
          continue;
        }
        s.attempt = log.attempt;
        s.size = log.from + log.text.length;
        if (log.text) setText((t) => t + log.text);
        if (s.size < log.size && log.text) s.again = true;
      } while (s.again);
    } catch {
      // La prochaine annonce relancera la lecture.
    } finally {
      s.busy = false;
    }
  }, [repo, job.id]);
  useEffect(() => { void load(); }, [load, job.status, job.attempt]);
  useLive([`job:${job.id}`], () => void load());
  useEffect(() => { if (follow.current && box.current) box.current.scrollTop = box.current.scrollHeight; }, [text]);
  return <pre className="log" ref={box} tabIndex={0} aria-label={`Journal de ${job.name}`} onScroll={(e) => { const b = e.currentTarget; follow.current = b.scrollTop + b.clientHeight > b.scrollHeight - 40; }}>{cleanLog(text) || WAITING[job.status] || (job.status === "RUNNING" ? "Démarrage…" : "Aucune sortie.")}</pre>;
}
