import { type FormEvent, useCallback, useEffect, useRef, useState } from "react";
import { Compose } from "./Compose";
import { call, ErrorText, go, plural, query, refresh, useData, useLocation, useTick, useTitle } from "./lib";
import { type Draft, empty, type Folder, type Me, type Message, reopen, type Settings, shortDate, type Thread } from "./mail";
import { Reader } from "./Reader";
import { Dialog, folderIcon, Icon, type Notice, Snack, Stamp } from "./ui";

const ORDER = ["inbox", "drafts", "sent", "archive", "junk", "trash"];
export const sorted = (folders: Folder[]) => [...folders].sort((a, b) => (a.role ? ORDER.indexOf(a.role) : 9) - (b.role ? ORDER.indexOf(b.role) : 9) || a.name.localeCompare(b.name, "fr"));

export function Mail({ me, signOut }: { me: Me; signOut: () => void }) {
  const url = useLocation(), [, page, a, b] = url.pathname.split("/");
  const folders = useData<Folder[]>("/folders"), settings = useData<Settings>("/settings");
  const search = page === "recherche" ? (url.searchParams.get("q") ?? "") : null;
  const inbox = folders.data?.find((f) => f.role === "inbox");
  const folder = search !== null ? undefined : folders.data?.find((f) => f.id === (page === "dossier" ? Number(a) : inbox?.id));
  const thread = Number(search !== null ? a : b) || null;
  const base = search !== null ? "/recherche" : `/dossier/${folder?.id}`, tail = search !== null ? query({ q: search }) : "";
  const [writing, setWriting] = useState<Draft | null>(null), [notice, setNotice] = useState<Notice | null>(null), [help, setHelp] = useState(false), [open, setOpen] = useState(false);
  const closeNotice = useCallback(() => setNotice(null), []);
  const threadOpen = useCallback((id: number | null) => go(id ? `${base}/${id}${tail}` : base + tail), [base, tail]);
  const s = settings.data;
  useTitle(folder ? `${folder.name}${folder.role === "inbox" && folder.unread ? ` (${folder.unread})` : ""}` : search !== null ? "Recherche" : "");
  useEffect(() => { setOpen(false); }, [url.href]);

  const fail = (e: unknown) => setNotice({ text: e instanceof Error ? e.message : "Une erreur est survenue." });
  const edit = async (id: number) => { try { setWriting(reopen(await call<Message>("GET", `/messages/${id}`))); } catch (e) { fail(e); } };
  const act = async (action: string, threads: number[], more: { to?: number; messages?: number[] } = {}) => {
    try {
      const done = await call<{ moved?: { id: number; folder: number }[] }>("POST", "/threads/actions", { action, threads, folder: folder?.id, ...more });
      refresh();
      if (action === "move") {
        const to = folders.data?.find((f) => f.id === more.to), n = threads.length || 1;
        if (thread && threads.includes(thread)) threadOpen(null);
        setNotice({ text: `${plural(n, "conversation")} : ${to?.name ?? "déplacée"}`, undo: async () => { try { await call("POST", "/threads/actions", { action: "restore", moved: done.moved }); refresh(); } catch (e) { fail(e); } } });
      } else if (action === "delete") { if (thread && threads.includes(thread)) threadOpen(null); setNotice({ text: "Supprimé définitivement." }); }
      return true;
    } catch (e) { fail(e); return false; }
  };
  const sent = (id: number, seconds: number) => {
    setWriting(null);
    refresh();
    setNotice(seconds ? { text: "Message envoyé.", undo: async () => { try { await call("POST", `/send/${id}/undo`); refresh(); await edit(id); } catch (e) { fail(e); } } } : { text: "Message envoyé." });
  };
  const write = () => s && setWriting(empty(s.addresses[0]!, s.signature));

  useEffect(() => {
    const key = (e: KeyboardEvent) => {
      const t = e.target as HTMLElement;
      if (e.ctrlKey || e.metaKey || e.altKey || t.closest("input:not([type=checkbox]), textarea, select, dialog, [contenteditable]")) return;
      if (e.key === "c") { e.preventDefault(); write(); }
      else if (e.key === "/") { e.preventDefault(); document.querySelector<HTMLInputElement>("#q")?.focus(); }
      else if (e.key === "?") setHelp(true);
      else if (e.key === "u" && thread) threadOpen(null);
    };
    addEventListener("keydown", key);
    return () => removeEventListener("keydown", key);
  });
  const find = (e: FormEvent<HTMLFormElement>) => { e.preventDefault(); const q = String(new FormData(e.currentTarget).get("q")).trim(); go(q ? `/recherche${query({ q })}` : "/"); };

  return (
    <div className={`mail${thread ? " reading" : ""}${open ? " menu" : ""}`}>
      <Side me={me} folders={folders} current={folder?.id} write={write} signOut={signOut} close={() => setOpen(false)} />
      <section className="list" aria-label={folder?.name ?? "Recherche"}>
        <div className="top">
          <button className="quiet only-small" onClick={() => setOpen(true)} aria-label="Dossiers" aria-expanded={open}><Icon name="menu" /></button>
          <form role="search" onSubmit={find}><Icon name="search" /><input id="q" name="q" type="search" key={search ?? ""} defaultValue={search ?? ""} placeholder="Chercher" aria-label="Chercher dans le courrier" /></form>
          <button className="primary only-small" onClick={write} aria-label="Écrire"><Icon name="write" /></button>
        </div>
        {folders.error && !folders.data ? <ErrorText error={folders.error} /> : null}
        {page === "dossier" && folders.data && !folder && <p className="empty">Ce dossier n'existe pas. <a href="/">Retour à la réception</a></p>}
        {(folder || search !== null) && folders.data && <Threads key={folder?.id ?? `q${search}`} folder={folder} search={search} folders={folders.data} current={thread} open={threadOpen} act={act} edit={edit} notify={setNotice} me={me} />}
      </section>
      <main className="read">
        {thread && s && folders.data ? <Reader key={thread} id={thread} folder={folder} folders={folders.data} settings={s} back={() => threadOpen(null)} act={act} write={setWriting} edit={edit} /> : <p className="nothing">{folder ? (folder.unread ? plural(folder.unread, "message non lu", "messages non lus") : "Tout est lu.") : ""}<br /><button className="quiet" onClick={() => setHelp(true)}>Raccourcis clavier : ?</button></p>}
      </main>
      {writing && s && <Compose key={writing.draft ?? writing.replyTo ?? 0} start={writing} settings={s} sent={sent} close={(text) => { setWriting(null); refresh(); if (text) setNotice({ text }); }} />}
      <Snack notice={notice} close={closeNotice} />
      {help && <Dialog title="Raccourcis clavier" close={() => setHelp(false)}><dl className="keys">{[["j  k", "conversation suivante, précédente"], ["Entrée", "ouvrir"], ["u", "revenir à la liste"], ["x", "cocher"], ["e", "archiver"], ["#", "jeter"], ["s", "suivre"], ["m", "marquer non lu"], ["r  a  f", "répondre, à tous, transférer"], ["c", "écrire"], ["/", "chercher"]].map(([k, v]) => <div key={k}><dt>{k}</dt><dd>{v}</dd></div>)}</dl></Dialog>}
    </div>
  );
}

export function Side({ me, folders, current, write, signOut, close, page }: { me: Me; folders: { data?: Folder[] }; current?: number; write?: () => void; signOut: () => void; close?: () => void; page?: string }) {
  return (
    <nav className="side" aria-label="Dossiers">
      <div className="side-head"><a href="/" className="brand">Pli</a>{close && <button className="quiet only-small" onClick={close} aria-label="Fermer le menu"><Icon name="close" /></button>}</div>
      {write && <button className="write" onClick={write}><Icon name="write" />Écrire</button>}
      <ul>
        {sorted(folders.data ?? []).map((f) => {
          const n = f.role === "drafts" ? f.total : ["sent", "trash"].includes(f.role ?? "") ? 0 : f.unread;
          return <li key={f.id} className={f.role ? "" : "own"}><a href={f.role === "inbox" ? "/" : `/dossier/${f.id}`} aria-current={f.id === current ? "page" : undefined}><Icon name={folderIcon(f.role)} /><span>{f.name}</span>{n > 0 && <b aria-label={f.role === "drafts" ? plural(n, "brouillon") : plural(n, "non lu", "non lus")}>{n}</b>}</a></li>;
        })}
      </ul>
      <div className="side-foot">
        <a href="/reglages" aria-current={page === "reglages" ? "page" : undefined}><Icon name="settings" /><span>Réglages</span></a>
        {me.admin && <a href="/administration" aria-current={page === "administration" ? "page" : undefined}><Icon name="folder" /><span>Administration</span></a>}
        <p title={me.email}>{me.email}</p>
        <button className="quiet" onClick={signOut}>Se déconnecter</button>
      </div>
    </nav>
  );
}

type Page = { threads: Thread[]; next: string | null; everywhere: boolean };
type ListProps = { folder?: Folder; search: string | null; folders: Folder[]; current: number | null; open: (id: number | null) => void; act: (action: string, threads: number[], more?: { to?: number }) => Promise<boolean>; edit: (id: number) => void; notify: (n: Notice) => void; me: Me };

function Threads({ folder, search, folders, current, open, act, edit, notify, me }: ListProps) {
  const [pages, setPages] = useState(1), [state, setState] = useState<{ data?: Page; error?: unknown }>({}), [checked, setChecked] = useState<Set<number>>(new Set()), [unread, setUnread] = useState(false), [cursor, setCursor] = useState<number | null>(null), [asking, setAsking] = useState(false);
  const now = useTick(), latest = useRef(0), more = useRef(false);
  useEffect(() => {
    // Une seule lecture compte : la dernière demandée.
    const turn = ++latest.current;
    (async () => {
      try {
        const threads: Thread[] = [];
        let next: string | null = null, everywhere = false;
        for (let i = 0; i < pages && (i === 0 || next); i++) {
          const p: Page = await call<Page>("GET", `/threads${query({ folder: folder?.id, q: search, unread: unread ? 1 : null, before: next })}`);
          threads.push(...p.threads.filter((t) => !threads.some((x) => x.id === t.id)));
          next = p.next;
          everywhere = p.everywhere;
        }
        if (turn === latest.current) { setState({ data: { threads, next, everywhere } }); more.current = false; }
      } catch (error) { if (turn === latest.current) setState((s) => ({ data: s.data, error })); }
    })();
    return () => { latest.current++; };
  }, [folder?.id, search, unread, pages, now]);
  const list = state.data?.threads ?? [], role = folder?.role;
  const at = (id: number | null) => list.findIndex((t) => t.id === id);
  const picked = list.filter((t) => checked.has(t.id)).map((t) => t.id);
  const byRole = (r: string) => folders.find((f) => f.role === r)!.id;
  const bulk = async (action: string, ids: number[], to?: number) => { if (ids.length && await act(action, ids, { to })) setChecked(new Set()); };
  const toggle = (id: number) => setChecked((c) => { const n = new Set(c); if (!n.delete(id)) n.add(id); return n; });
  const show = (t: Thread) => (role === "drafts" && t.draft && t.count === 1 ? edit(t.draft) : open(t.id));

  useEffect(() => {
    const key = (e: KeyboardEvent) => {
      if (e.ctrlKey || e.metaKey || e.altKey || (e.target as HTMLElement).closest("input:not([type=checkbox]), textarea, select, dialog")) return;
      const here = current ?? cursor, i = at(here), targets = picked.length ? picked : here && i >= 0 ? [here] : [];
      if (e.key === "j" || e.key === "k") {
        const t = list[Math.max(0, Math.min(list.length - 1, i < 0 ? 0 : i + (e.key === "j" ? 1 : -1)))];
        if (!t) return;
        if (current) open(t.id); else setCursor(t.id);
        document.getElementById(`t${t.id}`)?.focus();
      } else if (e.key === "x" && here) toggle(here);
      else if (e.key === "e" && role !== "archive") void bulk("move", targets, byRole("archive"));
      else if (e.key === "#" && role !== "trash") void bulk("move", targets, byRole("trash"));
      else if (e.key === "s" && targets.length) void bulk(list[at(targets[0]!)]!.starred ? "unstar" : "star", targets);
      else if (e.key === "m" && targets.length) { if (current) open(null); void bulk("unread", targets); }
    };
    addEventListener("keydown", key);
    return () => removeEventListener("keydown", key);
  });

  if (!state.data) return state.error ? <ErrorText error={state.error} /> : <p className="empty" role="status">Chargement…</p>;
  return (
    <>
      <div className="bar">
        {picked.length ? (
          <div role="toolbar" aria-label="Conversations cochées" className="tools">
            <b>{picked.length} <span className="unseen">{picked.length > 1 ? "cochées" : "cochée"}</span></b>
            {role !== "archive" && <button className="quiet" onClick={() => bulk("move", picked, byRole("archive"))} aria-label="Archiver" title="Archiver"><Icon name="archive" /></button>}
            {role === "trash" || role === "junk" ? <button className="quiet" onClick={() => bulk("delete", picked)}>Supprimer</button> : <button className="quiet" onClick={() => bulk("move", picked, byRole("trash"))} aria-label="Jeter" title="Jeter"><Icon name="trash" /></button>}
            <button className="quiet" onClick={() => bulk("read", picked)}>Lu</button><button className="quiet" onClick={() => bulk("unread", picked)}>Non lu</button>
            <MoveTo folders={folders} from={folder?.id} move={(to) => bulk("move", picked, to)} />
            <button className="quiet" onClick={() => setChecked(new Set())} aria-label="Tout décocher"><Icon name="close" /></button>
          </div>
        ) : (
          <>
            <h1>{folder?.name ?? "Recherche"}</h1>
            {folder && <label className="switch"><input type="checkbox" checked={unread} onChange={(e) => { setUnread(e.target.checked); setPages(1); }} />Non lus</label>}
            {(role === "trash" || role === "junk") && folder!.total > 0 && <button className="quiet" onClick={() => setAsking(true)}>Vider</button>}
          </>
        )}
      </div>
      {state.error ? <ErrorText error={state.error} /> : null}
      {(role === "trash" || role === "junk") && <p className="note">Ce dossier se vide seul au bout de 30 jours.</p>}
      {search !== null && !list.length && <p className="note">On peut préciser : <code>de:marie</code> <code>à:paul</code> <code>sujet:devis</code> <code>dans:archives</code> <code>avec:pièce</code> <code>est:nonlu</code> <code>après:2026-01-31</code></p>}
      {!list.length && <p className="empty">{search !== null ? "Aucun message trouvé." : unread ? "Tout est lu." : role === "inbox" ? "Rien au courrier." : "Ce dossier est vide."}</p>}
      <ul className="threads">
        {list.map((t) => (
          <li key={t.id} className={`${t.unread ? "unread" : ""}${t.id === current ? " current" : ""}${t.id === cursor && !current ? " cursor" : ""}`}>
            <input type="checkbox" checked={checked.has(t.id)} onChange={() => toggle(t.id)} aria-label={`Cocher « ${t.subject || "Sans objet"} »`} />
            <a id={`t${t.id}`} href={role === "drafts" ? "/" : `${folder ? `/dossier/${folder.id}` : "/recherche"}/${t.id}${search !== null ? query({ q: search }) : ""}`} aria-current={t.id === current ? "true" : undefined} onClick={(e) => { if (e.metaKey || e.ctrlKey || e.shiftKey) return; e.preventDefault(); show(t); }} onFocus={() => setCursor(t.id)}>
              <Stamp who={role === "sent" || role === "drafts" ? { name: t.recipients || "?", email: t.recipients } : (t.people.findLast((p) => p.name !== "moi") ?? { name: me.name, email: me.email })} />
              <span className="who">{t.unread && <span className="unseen">Non lu. </span>}{role === "sent" || role === "drafts" ? <>{role === "sent" && "À "}{t.recipients.replace(/ <[^>]*>/g, "") || "Sans destinataire"}</> : t.people.map((p) => p.name).join(", ")}{t.count > 1 && <small> {t.count}</small>}</span>
              <time dateTime={new Date(t.at).toISOString()}>{shortDate(t.at)}</time>
              <span className="subject">{t.draft && role !== "drafts" && <em>Brouillon </em>}{t.subject || "Sans objet"}</span>
              <span className="snippet">{t.snippet}</span>
              <span className="marks">{t.attachments && <span title="Pièce jointe"><Icon name="clip" /><span className="unseen">Pièce jointe</span></span>}</span>
            </a>
            <button className={`quiet star${t.starred ? " on" : ""}`} aria-pressed={t.starred} aria-label={`Suivre « ${t.subject || "Sans objet"} »`} onClick={() => act(t.starred ? "unstar" : "star", [t.id])}><Icon name="star" full={t.starred} /></button>
          </li>
        ))}
      </ul>
      {state.data.next && <button className="more" disabled={more.current} onClick={() => { more.current = true; setPages((p) => p + 1); }}>Afficher la suite</button>}
      {asking && <Dialog title={`Vider « ${folder!.name} » ?`} close={() => setAsking(false)}><p>{plural(folder!.total, "message sera supprimé", "messages seront supprimés")} pour de bon.</p><p className="row"><button className="danger" onClick={async () => { setAsking(false); try { await call("POST", `/folders/${folder!.id}/empty`); refresh(); } catch (e) { notify({ text: (e as Error).message }); } }}>Vider</button><button onClick={() => setAsking(false)}>Annuler</button></p></Dialog>}
    </>
  );
}

export function MoveTo({ folders, from, move }: { folders: Folder[]; from?: number; move: (to: number) => void }) {
  return (
    <select className="move" value="" aria-label="Déplacer vers" onChange={(e) => move(Number(e.target.value))}>
      <option value="" disabled>Déplacer…</option>
      {sorted(folders).filter((f) => f.id !== from && f.role !== "drafts" && f.role !== "sent").map((f) => <option key={f.id} value={f.id}>{f.name}</option>)}
    </select>
  );
}
