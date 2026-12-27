import { type FormEvent, type ReactNode, useEffect, useState } from "react";
import { Ago, call, ErrorText, go, Loaded, plural, Prose, query, short, State, Status, useAction, useData, useLocation, useTitle } from "./lib";
import { apiOf, canWrite, type Entry, type Label, type Member, type Repo, type RepoProps, type Ticket, type TicketPage, urlOf } from "./types";

export const LabelChip = ({ label }: { label: Label }) => <span className={`label tone${label.tone}`}>{label.name}</span>;

export function TicketList({ repo, account, pulls }: RepoProps & { pulls: boolean }) {
  const { searchParams, pathname } = useLocation();
  const open = searchParams.get("etat") !== "fermes";
  const label = searchParams.get("etiquette");
  const q = searchParams.get("q") ?? "";
  const page = Number(searchParams.get("page") ?? 1);
  const labels = useData<Label[]>(`${apiOf(repo)}/labels`);
  const tickets = useData<TicketPage>(`${apiOf(repo)}/tickets${query({ pulls, open, label, q, page })}`, ["tickets", ...(pulls ? ["pipelines"] : [])]);
  useTitle(`${pulls ? "Demandes de fusion" : "Tickets"} · ${repo.name}`);
  const to = (values: { etat?: string; etiquette?: string | null; q?: string; page?: number }) => pathname + query({ etat: open ? undefined : "fermes", etiquette: label, q, ...values });
  return (
    <>
      <div className="tools">
        <form role="search" className="row" onSubmit={(e) => { e.preventDefault(); go(to({ q: String(new FormData(e.currentTarget).get("q")) })); }}>
          <input name="q" type="search" key={q} defaultValue={q} aria-label="Chercher" placeholder="Mots ou #numéro" /><button>Chercher</button>
        </form>
        {labels.data && labels.data.length > 0 && <select aria-label="Étiquette" value={label ?? ""} onChange={(e) => go(to({ etiquette: e.target.value || null }))}><option value="">Toutes les étiquettes</option>{labels.data.map((l) => <option key={l.id} value={l.id}>{l.name}</option>)}</select>}
        {pulls ? canWrite(repo) && <a className="button primary push" href={`${urlOf(repo)}/fusions/nouvelle`}>Nouvelle demande</a> : account && <a className="button primary push" href={`${urlOf(repo)}/tickets/nouveau`}>Nouveau ticket</a>}
      </div>
      <Loaded from={tickets}>{(t) => (
        <>
          <nav aria-label="État" className="switch"><a href={to({ etat: undefined })} aria-current={open ? "page" : undefined}>{t.open} {pulls ? (t.open > 1 ? "ouvertes" : "ouverte") : t.open > 1 ? "ouverts" : "ouvert"}</a><a href={to({ etat: "fermes" })} aria-current={open ? undefined : "page"}>{t.closed} {pulls ? "terminée" : "fermé"}{t.closed > 1 ? "s" : ""}</a></nav>
          {t.items.length === 0 ? <p className="muted">{q || label ? "Rien ne correspond à ces critères." : open ? (pulls ? "Aucune demande en attente." : "Aucun ticket ouvert.") : "Rien ici pour l'instant."}</p> : (
            <ul className="list box">{t.items.map((i) => (
              <li key={i.number}>
                <div><a className="strong" href={`${urlOf(repo)}/${pulls ? "fusions" : "tickets"}/${i.number}`}>{i.title}</a> {i.labels.map((id) => labels.data?.find((l) => l.id === id)).filter((l) => l !== undefined).map((l) => <LabelChip key={l.id} label={l} />)}
                  <p className="muted">#{i.number}, par {i.author} <Ago date={i.createdAt} />{i.comments > 0 && `, ${plural(i.comments, "commentaire")}`}</p></div>
                <div className="row">{i.ci && <Status value={i.ci} />}{!open && <State value={i.state} pull={pulls} />}</div>
              </li>
            ))}</ul>
          )}
          <div className="row">{page > 1 && <a className="button" href={to({ page: page - 1 })}>Page précédente</a>}{t.more && <a className="button" href={to({ page: page + 1 })}>Page suivante</a>}</div>
        </>
      )}</Loaded>
    </>
  );
}

export function NewTicket({ repo }: RepoProps) {
  const { busy, error, run } = useAction();
  useTitle(`Nouveau ticket · ${repo.name}`);
  function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const body = Object.fromEntries(new FormData(e.currentTarget));
    void run(async () => go(`${urlOf(repo)}/tickets/${(await call<{ number: number }>("POST", `${apiOf(repo)}/tickets`, body)).number}`));
  }
  return (
    <form className="stack narrow" onSubmit={submit}>
      <h2>Nouveau ticket</h2>
      <label>Titre<input name="title" required maxLength={200} /></label>
      <label>Description<textarea name="body" rows={10} maxLength={50_000} /><small>Markdown accepté. @identifiant prévient quelqu'un, #12 renvoie à un ticket.</small></label>
      <ErrorText error={error} />
      <div><button className="primary" disabled={busy}>Ouvrir le ticket</button></div>
    </form>
  );
}

export function useTicket(repo: Repo, number: number) {
  return useData<Ticket>(`${apiOf(repo)}/tickets/${number}`, [`ticket:${number}`]);
}

export function TicketPageView({ repo, account, number }: RepoProps & { number: number }) {
  const ticket = useTicket(repo, number);
  const isPull = ticket.data?.pull;
  // Les renvois « #12 » ne savent pas si c'est un ticket ou une demande de fusion.
  useEffect(() => { if (isPull) go(`${urlOf(repo)}/fusions/${number}`, true); }, [isPull, repo, number]);
  return <Loaded from={ticket}>{(t) => t.pull ? null : (
    <>
      <TicketHeader repo={repo} ticket={t} reload={ticket.reload} />
      <div className="with-side">
        <Discussion repo={repo} username={account?.username} ticket={t} reload={ticket.reload} />
        <Side repo={repo} ticket={t} reload={ticket.reload} />
      </div>
    </>
  )}</Loaded>;
}

export function TicketHeader({ repo, ticket, reload, children }: { repo: Repo; ticket: Ticket; reload: () => Promise<void>; children?: ReactNode }) {
  const [editing, setEditing] = useState(false);
  const { busy, error, run } = useAction();
  useTitle(`${ticket.title} (#${ticket.number}) · ${repo.name}`);
  return (
    <div className="ticket-head">
      {editing ? (
        <form className="row" onSubmit={(e) => { e.preventDefault(); const title = String(new FormData(e.currentTarget).get("title")); void run(async () => { await call("PATCH", `${apiOf(repo)}/tickets/${ticket.number}`, { title }); await reload(); setEditing(false); }); }}>
          <input name="title" aria-label="Titre" defaultValue={ticket.title} required maxLength={200} autoFocus /><button className="primary" disabled={busy}>Enregistrer</button><button type="button" onClick={() => setEditing(false)}>Abandonner</button>
        </form>
      ) : <div className="title-row"><h2>{ticket.title} <span className="muted">#{ticket.number}</span></h2>{ticket.canEdit && <button onClick={() => setEditing(true)}>Renommer</button>}</div>}
      <ErrorText error={error} />
      <p className="row"><State value={ticket.state} pull={ticket.pull} />{children ?? <span className="muted">Ouvert par {ticket.author} <Ago date={ticket.createdAt} /></span>}</p>
    </div>
  );
}

function Written({ author, date, edited, html, body, canEdit, onSave, tag }: { author: string | null; date: string; edited?: string | null; html: string; body: string; canEdit: boolean; onSave?: (body: string) => Promise<unknown>; tag?: ReactNode }) {
  const [editing, setEditing] = useState(false);
  const { busy, error, run } = useAction();
  return (
    <article className="written">
      <header><strong>{author}</strong> <span className="muted"><Ago date={date} />{edited && ", modifié"}</span> {tag}{canEdit && !editing && <button className="link push" onClick={() => setEditing(true)}>Modifier</button>}</header>
      {editing ? (
        <form className="stack" onSubmit={(e) => { e.preventDefault(); const text = String(new FormData(e.currentTarget).get("body")); void run(async () => { await onSave!(text); setEditing(false); }); }}>
          <textarea name="body" aria-label="Texte" rows={8} defaultValue={body} maxLength={50_000} autoFocus />
          <ErrorText error={error} />
          <div className="row"><button className="primary" disabled={busy}>Enregistrer</button><button type="button" onClick={() => setEditing(false)}>Abandonner</button></div>
        </form>
      ) : html ? <Prose html={html} /> : <p className="muted">Sans description.</p>}
    </article>
  );
}

const EVENTS: Record<string, string> = { CLOSE: "a fermé", REOPEN: "a rouvert", PUSH: "a envoyé", MERGE: "a fusionné" };

function Event({ repo, entry }: { repo: Repo; entry: Entry }) {
  return (
    <p className="event muted">
      <strong>{entry.author ?? "Enclume"}</strong> {EVENTS[entry.kind]} {entry.kind === "PUSH" && entry.body.toLowerCase()} {entry.sha && <a href={`${urlOf(repo)}/commit/${entry.sha}`}><code>{short(entry.sha)}</code></a>} <Ago date={entry.createdAt} />
      {entry.kind !== "PUSH" && entry.body && <>. <span dangerouslySetInnerHTML={{ __html: entry.html.replace(/^<p>|<\/p>\s*$/g, "") }} /></>}
    </p>
  );
}

export function Discussion({ repo, username, ticket, reload, children }: { repo: Repo; username?: string; ticket: Ticket; reload: () => Promise<void>; children?: ReactNode }) {
  const { busy, error, run } = useAction();
  const base = `${apiOf(repo)}/tickets/${ticket.number}`;
  const send = (form: HTMLFormElement, then?: () => Promise<unknown>) => {
    const body = String(new FormData(form).get("body")).trim();
    void run(async () => {
      if (body) await call("POST", `${base}/comments`, { body });
      form.reset();
      await then?.();
      await reload();
    });
  };
  return (
    <div className="stack discussion">
      <Written author={ticket.author} date={ticket.createdAt} html={ticket.html} body={ticket.body} canEdit={ticket.canEdit} onSave={async (body) => { await call("PATCH", base, { body }); await reload(); }} />
      {ticket.entries.map((e) => e.kind === "COMMENT" || e.kind === "APPROVE" || e.kind === "REQUEST_CHANGES" ? (
        e.kind !== "COMMENT" && !e.html ? <p className="event" key={e.id}><strong>{e.author}</strong> <Verdict entry={e} /> <span className="muted"><Ago date={e.createdAt} /></span></p>
          : <Written key={e.id} author={e.author} date={e.createdAt} edited={e.editedAt} html={e.html} body={e.body} canEdit={e.kind === "COMMENT" && e.author === username} onSave={async (body) => { await call("PATCH", `${base}/comments/${e.id}`, { body }); await reload(); }} tag={e.kind !== "COMMENT" && <Verdict entry={e} />} />
      ) : <Event key={e.id} repo={repo} entry={e} />)}
      {children}
      {username ? (
        <form className="stack" onSubmit={(e) => { e.preventDefault(); send(e.currentTarget); }}>
          <label>Commenter<textarea name="body" rows={4} maxLength={50_000} required /></label>
          <ErrorText error={error} />
          <div className="row">
            <button className="primary" disabled={busy}>Commenter</button>
            {ticket.canEdit && ticket.state !== "MERGED" && <button type="button" disabled={busy} onClick={(e) => send(e.currentTarget.form!, () => call("PUT", `${base}/state`, { open: ticket.state !== "OPEN" }))}>{ticket.state === "OPEN" ? "Fermer" : "Rouvrir"}</button>}
          </div>
        </form>
      ) : <p className="muted"><a href="/connexion">Connectez-vous</a> pour commenter.</p>}
    </div>
  );
}

const Verdict = ({ entry }: { entry: Entry }) => <span className={entry.kind === "APPROVE" ? "verdict yes" : "verdict no"}>{entry.kind === "APPROVE" ? "a approuvé" : "demande des corrections"}</span>;

export function Side({ repo, ticket, reload, children }: { repo: Repo; ticket: Ticket; reload: () => Promise<void>; children?: ReactNode }) {
  const write = canWrite(repo);
  const labels = useData<Label[]>(`${apiOf(repo)}/labels`);
  const members = useData<Member[]>(`${apiOf(repo)}/members`);
  const { busy, error, run } = useAction();
  const base = `${apiOf(repo)}/tickets/${ticket.number}`;
  const toggle = <T,>(list: T[], item: T) => (list.includes(item) ? list.filter((x) => x !== item) : [...list, item]);
  const save = (what: string, value: unknown) => void run(async () => { await call("PUT", `${base}/${what}`, value); await reload(); });
  const chosen = labels.data?.filter((l) => ticket.labels.includes(l.id)) ?? [];
  return (
    <aside className="side">
      {children}
      <ErrorText error={error} />
      <section><h3>Étiquettes</h3>
        <p className="row">{chosen.length === 0 && <span className="muted">Aucune</span>}{chosen.map((l) => <LabelChip key={l.id} label={l} />)}</p>
        {write && labels.data && labels.data.length > 0 && <details><summary>Changer</summary>{labels.data.map((l) => <label className="choice" key={l.id}><input type="checkbox" checked={ticket.labels.includes(l.id)} disabled={busy} onChange={() => save("labels", toggle(ticket.labels, l.id))} />{l.name}</label>)}</details>}
      </section>
      <section><h3>Confié à</h3>
        <p>{ticket.assignees.join(", ") || <span className="muted">Personne</span>}</p>
        {write && members.data && <details><summary>Changer</summary>{members.data.map((m) => <label className="choice" key={m.id}><input type="checkbox" checked={ticket.assignees.includes(m.username)} disabled={busy} onChange={() => save("assignees", toggle(ticket.assignees, m.username))} />{m.username}</label>)}</details>}
      </section>
    </aside>
  );
}
