import { Fragment, useEffect, useRef, useState } from "react";
import { call, ErrorText, refresh, useData } from "./lib";
import { type Address, blocks, type Draft, type Folder, forward, label, links, longDate, type Message, reply, type Settings, shortDate, size } from "./mail";
import { MoveTo } from "./Mail";
import { Icon, Stamp } from "./ui";

type Props = { id: number; folder?: Folder; folders: Folder[]; settings: Settings; back: () => void; act: (action: string, threads: number[], more?: { to?: number; messages?: number[] }) => Promise<boolean>; write: (d: Draft) => void; edit: (id: number) => void };

export function Reader({ id, folder, folders, settings, back, act, write, edit }: Props) {
  const thread = useData<{ messages: Message[] }>(`/threads/${id}${folder ? `?folder=${folder.id}` : ""}`), messages = thread.data?.messages;
  const [open, setOpen] = useState<Record<number, boolean>>({}), first = useRef<Set<number> | null>(null), title = useRef<HTMLHeadingElement>(null);
  const byRole = (r: string) => folders.find((f) => f.role === r)!.id;
  // Ce qui n'était pas lu en arrivant reste déplié, puis est marqué lu.
  if (messages && !first.current) first.current = new Set(messages.filter((m) => !m.read).map((m) => m.id));
  const unread = !!messages?.some((m) => !m.read), arrived = !!messages;
  const marked = useRef(false);
  useEffect(() => { if (arrived && unread && !marked.current) { marked.current = true; void call("POST", "/threads/actions", { action: "read", threads: [id] }).then(refresh, () => {}); } }, [arrived, unread, id]);
  useEffect(() => { if (arrived) title.current?.focus({ preventScroll: true }); }, [arrived]);

  const last = messages?.findLast((m) => m.role !== "drafts");
  const answer = (m: Message, all: boolean) => write(reply(m, all, settings.addresses, settings.signature));
  useEffect(() => {
    const key = (e: KeyboardEvent) => {
      if (!last || e.ctrlKey || e.metaKey || e.altKey || (e.target as HTMLElement).closest("input:not([type=checkbox]), textarea, select, dialog")) return;
      if (e.key === "r" || e.key === "a") { e.preventDefault(); answer(last, e.key === "a"); }
      if (e.key === "f") { e.preventDefault(); write(forward(last, settings.addresses, settings.signature)); }
    };
    addEventListener("keydown", key);
    return () => removeEventListener("keydown", key);
  });

  if (!messages) return <div className="reader"><button className="quiet" onClick={back}><Icon name="back" />Retour</button>{thread.error ? <ErrorText error={thread.error} /> : <p role="status" className="muted">Chargement…</p>}</div>;
  const starred = messages.some((m) => m.starred), role = folder?.role;
  return (
    <article className="reader">
      <div className="tools" role="toolbar" aria-label="Conversation">
        <button className="quiet" onClick={back} aria-label="Revenir à la liste" title="Revenir à la liste"><Icon name="back" /></button>
        {role !== "archive" && <button className="quiet" onClick={() => act("move", [id], { to: byRole("archive") })} aria-label="Archiver" title="Archiver"><Icon name="archive" /></button>}
        {role === "trash" || role === "junk" ? <button className="quiet" onClick={() => act("delete", [id])}>Supprimer</button> : <button className="quiet" onClick={() => act("move", [id], { to: byRole("trash") })} aria-label="Jeter" title="Jeter"><Icon name="trash" /></button>}
        {role === "junk" ? <button className="quiet" onClick={() => act("move", [id], { to: byRole("inbox") })}>Ce n'est pas indésirable</button> : <button className="quiet" onClick={() => act("move", [id], { to: byRole("junk") })} aria-label="Indésirable" title="Indésirable"><Icon name="junk" /></button>}
        <button className="quiet" onClick={() => { back(); void act("unread", [id]); }} aria-label="Marquer non lu" title="Marquer non lu"><Icon name="unread" /></button>
        <button className={`quiet star${starred ? " on" : ""}`} aria-pressed={starred} aria-label="Suivre" title="Suivre" onClick={() => act(starred ? "unstar" : "star", [id])}><Icon name="star" full={starred} /></button>
        <MoveTo folders={folders} from={folder?.id} move={(to) => act("move", [id], { to })} />
      </div>
      <h2 ref={title} tabIndex={-1}>{messages[0]!.subject || "Sans objet"}</h2>
      {thread.error ? <ErrorText error={thread.error} /> : null}
      {messages.map((m) => m.role === "drafts" ? (
        <section key={m.id} className="message draft" aria-label="Brouillon"><p><em>Brouillon</em> {m.text.slice(0, 200)}</p><p className="row"><button className="primary" onClick={() => edit(m.id)}>Reprendre</button><button onClick={() => act("delete", [], { messages: [m.id] })}>Supprimer</button></p></section>
      ) : (
        <One key={m.id} m={m} last={m === last} folders={folders} here={folder?.id} settings={settings} open={open[m.id] ?? (m === last || first.current!.has(m.id))} toggle={(v) => setOpen((o) => ({ ...o, [m.id]: v }))} reply={(all) => answer(m, all)} forward={() => write(forward(m, settings.addresses, settings.signature))} />
      ))}
      {last && <p className="row answer"><button className="primary" onClick={() => answer(last, false)}><Icon name="reply" />Répondre</button>{last.to.length + last.cc.length > 1 && <button onClick={() => answer(last, true)}>Répondre à tous</button>}<button onClick={() => write(forward(last, settings.addresses, settings.signature))}>Transférer</button></p>}
    </article>
  );
}

const people = (l: Address[]) => l.map((a) => (a.name ? `${a.name} <${a.email}>` : a.email)).join(", ");

function One({ m, last, folders, here, settings, open, toggle, reply, forward }: { m: Message; last: boolean; folders: Folder[]; here?: number; settings: Settings; open: boolean; toggle: (open: boolean) => void; reply: (all: boolean) => void; forward: () => void }) {
  const [images, setImages] = useState(m.images), [plain, setPlain] = useState(false), [details, setDetails] = useState(false), [error, setError] = useState<unknown>();
  const own = settings.addresses.includes(m.from.email.toLowerCase());
  const elsewhere = m.folder !== here && m.role !== "sent" ? folders.find((f) => f.id === m.folder)?.name : null;
  const trust = own && m.role === "sent" ? null : m.trust;
  return (
    <section className={`message${open ? "" : " folded"}`} aria-label={`Message de ${label(m.from)}`}>
      <header>
        <Stamp who={m.from} />
        <button className="from" aria-expanded={open} onClick={() => toggle(!open)}><b>{label(m.from)}</b>{open ? m.from.name && <span className="email">{m.from.email}</span> : <span className="snippet">{m.text.slice(0, 160)}</span>}</button>
        <time dateTime={new Date(m.at).toISOString()} title={longDate(m.at)}>{shortDate(m.at)}</time>
      </header>
      {open && (
        <div className="body">
          <p className="to">À {m.to.map((a) => (settings.addresses.includes(a.email.toLowerCase()) ? "moi" : label(a))).join(", ") || "personne"}{m.cc.length > 0 && <>, copie à {m.cc.map(label).join(", ")}</>} <button className="link" aria-expanded={details} onClick={() => setDetails(!details)}>Détails</button>{elsewhere && <span className="tag">{elsewhere}</span>}</p>
          {details && (
            <dl className="details">
              <dt>De</dt><dd>{people([m.from])}</dd><dt>À</dt><dd>{people(m.to)}</dd>{m.cc.length > 0 && <><dt>Copie</dt><dd>{people(m.cc)}</dd></>}{m.bcc.length > 0 && <><dt>Copie cachée</dt><dd>{people(m.bcc)}</dd></>}<dt>Date</dt><dd>{longDate(m.at)}</dd>
              {trust && <><dt>Preuves</dt><dd>{trust.spf === "interne" ? "Écrit par quelqu'un de ce serveur." : `Signé par ${trust.dkim.join(", ") || "personne"}. SPF : ${trust.spf}. DMARC : ${trust.dmarc}.`}</dd></>}
              <dt>Source</dt><dd><a href={`/api/messages/${m.id}/source`} download>Télécharger le message brut</a></dd>
            </dl>
          )}
          {trust?.dmarc === "fail" && <p className="warn" role="note"><b>Expéditeur douteux.</b> Rien ne prouve que ce message vient de {trust.domain}. Ne suivez pas ses liens sans vérifier.</p>}
          {m.leaving && !m.problem && <p className="note">En cours d'envoi…</p>}
          {m.problem && <p className="warn">Pas encore remis, nouvel essai prévu. Dernière réponse : {m.problem}</p>}
          {m.html && !plain && m.remote && !images && <p className="note">Images masquées : les afficher dit à l'expéditeur que vous avez lu. <button className="link" onClick={() => setImages(true)}>Afficher</button>{trust?.dmarc === "pass" && <> <button className="link" onClick={() => call("POST", `/messages/${m.id}/images`).then(() => setImages(true), setError)}>Toujours pour cette adresse</button></>}</p>}
          <ErrorText error={error} />
          {m.html && !plain ? <Frame src={`/api/messages/${m.id}/html${images ? "?images=1" : ""}`} title={`Message de ${label(m.from)}`} /> : <Text text={m.text} />}
          {m.attachments.length > 0 && <ul className="files" aria-label="Pièces jointes">{m.attachments.map((a) => <li key={a.part}><a href={`/api/messages/${m.id}/parts/${a.part}`} download={a.name}><Icon name="clip" /><span>{a.name}</span><small>{size(a.size)}</small></a></li>)}</ul>}
          <p className="foot">{!last && <><button className="link" onClick={() => reply(false)}>Répondre</button><button className="link" onClick={forward}>Transférer</button></>}{m.html && <button className="link" onClick={() => setPlain(!plain)}>{plain ? "Mise en page" : "Texte seul"}</button>}</p>
        </div>
      )}
    </section>
  );
}

function Text({ text }: { text: string }) {
  const [shown, setShown] = useState<Set<number>>(new Set()), all = blocks(text);
  const lines = (l: string[]) => links(l.join("\n")).map((x, i) => (typeof x === "string" ? <Fragment key={i}>{x}</Fragment> : <a key={i} href={x.href} target="_blank" rel="noopener noreferrer nofollow">{x.href}</a>));
  if (!all.length) return <p className="muted">Message vide.</p>;
  return <div className="text">{all.map((b, i) => !b.quoted || all.length === 1 ? <p key={i}>{lines(b.lines)}</p> : <div key={i}><button className="link fold" aria-expanded={shown.has(i)} onClick={() => setShown((s) => { const n = new Set(s); if (!n.delete(i)) n.add(i); return n; })}>{shown.has(i) ? "Masquer la citation" : "Voir la citation"}</button>{shown.has(i) && <blockquote>{lines(b.lines)}</blockquote>}</div>)}</div>;
}

/** Le HTML vit dans un cadre sans script. La page, elle, a le droit de le mesurer. */
function Frame({ src, title }: { src: string; title: string }) {
  const ref = useRef<HTMLIFrameElement>(null);
  const watch = useRef<ResizeObserver>(null);
  useEffect(() => () => watch.current?.disconnect(), []);
  const loaded = () => {
    const frame = ref.current!, body = frame.contentDocument?.body;
    if (!body) return;
    const fit = () => { frame.style.height = `${Math.min(20_000, body.getBoundingClientRect().height + 24)}px`; };
    watch.current?.disconnect();
    watch.current = new ResizeObserver(fit);
    watch.current.observe(body);
    fit();
  };
  return <iframe ref={ref} src={src} title={title} sandbox="allow-same-origin allow-popups allow-popups-to-escape-sandbox" onLoad={loaded} />;
}
