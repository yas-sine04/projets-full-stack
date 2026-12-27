import { type DragEvent, type FormEvent, useCallback, useEffect, useState } from "react";
import { Ago, call, dayOf, ErrorText, go, Loaded, plural, query, sizeOf, useAction, useData, useLocation, useTitle } from "./lib";
import { type Account, type Collection, type Doc, type Member, ROLES, TYPES } from "./types";
import { useUploads } from "./upload";

export function CollectionsPage() {
  const list = useData<Collection[]>("/collections");
  const { busy, error, run } = useAction();
  useTitle("Collections");
  function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const name = new FormData(e.currentTarget).get("name");
    void run(async () => go(`/collections/${(await call<{ id: number }>("POST", "/collections", { name })).id}`));
  }
  return (
    <main className="page">
      <h1>Collections</h1>
      <form className="row" onSubmit={submit}><label>Nouvelle collection<input name="name" required maxLength={80} placeholder="Location, Contrats…" autoComplete="off" /></label><button className="primary" disabled={busy}>Créer</button></form>
      <ErrorText error={error} />
      <Loaded from={list}>{(all) => all.length === 0 ? <p className="empty">Aucune collection. Chacune regroupe des documents et les personnes qui peuvent les lire.</p> : <ul className="rows">{all.map((c) => (
        <li key={c.id}><a className="strong" href={`/collections/${c.id}`}>{c.name}</a><span className="muted">{plural(c.documents, "document")} · {ROLES[c.role]}</span></li>
      ))}</ul>}</Loaded>
    </main>
  );
}

export function CollectionPage({ id, account }: { id: number; account: Account }) {
  const list = useData<Collection[]>("/collections");
  return <Loaded from={list}>{(all) => {
    const collection = all.find((c) => c.id === id);
    return collection ? <Detail key={id} collection={collection} account={account} reload={list.reload} /> : <main className="page"><h1>Collection introuvable</h1><p><a href="/collections">Voir mes collections</a></p></main>;
  }}</Loaded>;
}

function Detail({ collection: c, account, reload }: { collection: Collection; account: Account; reload: () => Promise<void> }) {
  const page = Number(useLocation().searchParams.get("page") ?? 1);
  const documents = useData<{ items: Doc[]; total: number }>(`/collections/${c.id}/documents${query({ page })}`);
  const { uploads, add, dismiss } = useUploads(c.id, useCallback(() => void documents.reload(), [documents.reload]));
  const { busy, error, run } = useAction();
  const [over, setOver] = useState(false);
  const canEdit = c.role !== "READER";
  useTitle(c.name);
  const waiting = documents.data?.items.some((d) => d.status === "PENDING" || d.status === "INDEXING");
  useEffect(() => {
    if (!waiting) return;
    const timer = setInterval(() => void documents.reload(), 1000);
    return () => clearInterval(timer);
  }, [waiting, documents.reload]);
  function drop(e: DragEvent) {
    e.preventDefault();
    setOver(false);
    if (e.dataTransfer.files.length) add([...e.dataTransfer.files]);
  }
  return (
    <main className="page collection">
      <div className="line"><h1>{c.name}</h1>{c.documents > 0 && <a className="button" href={`/${query({ collection: String(c.id) })}`}>Chercher dans cette collection</a>}</div>
      {canEdit && (
        <div className={over ? "drop over" : "drop"} onDragOver={(e) => { e.preventDefault(); setOver(true); }} onDragLeave={() => setOver(false)} onDrop={drop}>
          <label className="button primary">Choisir des fichiers<input type="file" multiple onChange={(e) => { add([...e.target.files!]); e.target.value = ""; }} /></label>
          <p>ou déposez-les ici. PDF, Word, OpenDocument, PowerPoint, HTML ou texte.</p>
        </div>
      )}
      {uploads.length > 0 && <ul className="uploads" aria-label="Envois">{uploads.map((u) => (
        <li key={u.key}><span>{u.name}</span>{u.error ? <><span className="error" role="alert">{u.error}</span><button onClick={() => dismiss(u.key)} aria-label={`Retirer ${u.name} de la liste`}>Retirer</button></> : <progress value={u.progress} aria-label={`Envoi de ${u.name}`} />}</li>
      ))}</ul>}
      <ErrorText error={error} />
      <Loaded from={documents}>{(d) => d.total === 0 ? (uploads.length === 0 && <p className="empty">Cette collection est vide.</p>) : (
        <>
          <ul className="rows">{d.items.map((x) => (
            <li key={x.id}>
              <div><a className="strong" href={`/documents/${x.id}`}>{x.title}</a><p className="meta">{x.status === "FAILED" ? x.fileName : `${TYPES[x.type]}, ${sizeOf(x.size)}`}{x.day && ` · ${dayOf(x.day)}`} · ajouté <Ago date={x.addedAt} /></p>{x.note && <p className={x.status === "FAILED" ? "error" : "note"}>{x.note}</p>}</div>
              {(x.status === "PENDING" || x.status === "INDEXING") && <span className="working" role="status">Lecture en cours</span>}
              {x.status === "FAILED" && canEdit && <div className="row">
                <button disabled={busy} aria-label={`Relire ${x.title}`} onClick={() => void run(async () => { await call("POST", `/documents/${x.id}/retry`); await documents.reload(); })}>Relire</button>
                <button disabled={busy} aria-label={`Supprimer ${x.title}`} onClick={() => void run(async () => { await call("DELETE", `/documents/${x.id}`); await documents.reload(); })}>Supprimer</button>
              </div>}
            </li>
          ))}</ul>
          {d.total > 50 && <nav className="line" aria-label="Pages">{page > 1 ? <a className="button" href={`/collections/${c.id}${query({ page: page - 1 })}`}>Plus récents</a> : <span />}<span>{plural(d.total, "document")}</span>{page * 50 < d.total ? <a className="button" href={`/collections/${c.id}${query({ page: page + 1 })}`}>Plus anciens</a> : <span />}</nav>}
        </>
      )}</Loaded>
      <Members collection={c} account={account} />
      {c.role === "OWNER" && <Settings collection={c} reload={reload} />}
    </main>
  );
}

function Members({ collection: c, account }: { collection: Collection; account: Account }) {
  const members = useData<Member[]>(`/collections/${c.id}/members`);
  const { busy, error, run } = useAction();
  const owner = c.role === "OWNER";
  const set = (email: unknown, role: unknown) => run(async () => { await call("PUT", `/collections/${c.id}/members`, { email, role }); await members.reload(); });
  return (
    <section><h2>Personnes</h2>
      <Loaded from={members}>{(all) => <ul className="rows">{all.map((m) => (
        <li key={m.id}><div><span className="strong">{m.name}</span><p className="meta">{m.email}</p></div>
          <div className="row">
            {owner && m.role !== "OWNER" ? <select aria-label={`Rôle de ${m.name}`} value={m.role} disabled={busy} onChange={(e) => void set(m.email, e.target.value)}><option value="READER">{ROLES.READER}</option><option value="EDITOR">{ROLES.EDITOR}</option></select> : <span className="muted">{ROLES[m.role]}</span>}
            {m.role !== "OWNER" && (owner || m.id === account.id) && <button disabled={busy} aria-label={m.id === account.id ? "Quitter la collection" : `Retirer ${m.name}`} onClick={() => void run(async () => { await call("DELETE", `/collections/${c.id}/members/${m.id}`); if (m.id === account.id) go("/collections"); else await members.reload(); })}>{m.id === account.id ? "Quitter" : "Retirer"}</button>}
          </div>
        </li>
      ))}</ul>}</Loaded>
      {owner && <form className="row" onSubmit={(e) => { e.preventDefault(); const element = e.currentTarget; const form = new FormData(element); void set(form.get("email"), form.get("role")).then((done) => { if (done) element.reset(); }); }}>
        <label>Adresse e-mail<input name="email" type="email" required autoComplete="off" /></label><label>Permission<select name="role"><option value="READER">{ROLES.READER}</option><option value="EDITOR">{ROLES.EDITOR}</option></select></label><button className="primary" disabled={busy}>Ajouter</button>
      </form>}
      <ErrorText error={error} />
    </section>
  );
}

function Settings({ collection: c, reload }: { collection: Collection; reload: () => Promise<void> }) {
  const { busy, error, run } = useAction();
  return (
    <section><h2>Réglages</h2>
      <form className="row" onSubmit={(e) => { e.preventDefault(); const name = new FormData(e.currentTarget).get("name"); void run(async () => { await call("PATCH", `/collections/${c.id}`, { name }); await reload(); }); }}>
        <label>Nom<input name="name" defaultValue={c.name} required maxLength={80} autoComplete="off" /></label><button disabled={busy}>Renommer</button>
        <button type="button" className="danger" disabled={busy} onClick={() => { if (confirm(`Supprimer « ${c.name} » et ses ${plural(c.documents, "document")} ? C'est définitif.`)) void run(async () => { await call("DELETE", `/collections/${c.id}`); go("/collections"); }); }}>Supprimer la collection</button>
      </form>
      <ErrorText error={error} />
    </section>
  );
}
