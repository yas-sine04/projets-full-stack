import { type KeyboardEvent, useCallback, useEffect, useId, useRef, useState } from "react";
import { ApiError, call, ErrorText, query, refresh } from "./lib";
import { type Address, attached, complete, type Draft, label, lastToken, type Message, type Settings, size } from "./mail";
import { Icon } from "./ui";

export function Compose({ start, settings, sent, close }: { start: Draft; settings: Settings; sent: (id: number, undoSeconds: number) => void; close: (notice?: string) => void }) {
  const [draft, setDraft] = useState(start), [copies, setCopies] = useState(!!(start.cc || start.bcc)), [state, setState] = useState(""), [error, setError] = useState<unknown>(), [busy, setBusy] = useState(false), [uploading, setUploading] = useState<string[]>([]);
  const now = useRef(draft), saved = useRef(content(start)), chain = useRef<Promise<unknown>>(Promise.resolve()), over = useRef(false), text = useRef<HTMLTextAreaElement>(null), picker = useRef<HTMLInputElement>(null);
  now.current = draft;
  const change = (more: Partial<Draft>) => { setDraft((d) => ({ ...d, ...more })); setError(undefined); };

  /** Une chose à la fois : un enregistrement ne doit pas croiser l'envoi, sinon le brouillon survivrait au message. */
  const save = useCallback(() => {
    const work = chain.current.then(async () => {
      const d = now.current, body = content(d);
      if (over.current || body === saved.current) return;
      setState("Enregistrement…");
      const m = await call<Message>("POST", "/drafts", payload(d));
      saved.current = body;
      // Le brouillon enregistré contient désormais les fichiers : on les désigne là où ils sont.
      const files = attached(m), moved = new Map(d.attachments.map((a, i) => [a.key, files[i]!.ref]));
      const update = (x: Draft): Draft => ({ ...x, draft: m.id, attachments: x.attachments.map((a) => ({ ...a, ref: moved.get(a.key) ?? a.ref })) });
      now.current = update(now.current);
      setDraft(update);
      setState("Brouillon enregistré");
    });
    chain.current = work.catch(() => {});
    return work;
  }, []);
  const changed = content(draft) !== saved.current;
  useEffect(() => { if (!changed) return; const t = setTimeout(() => save().catch((e) => { setState("Brouillon non enregistré"); setError(e); }), 1500); return () => clearTimeout(t); }, [changed, draft, save]);
  useEffect(() => { const warn = (e: BeforeUnloadEvent) => { if (content(now.current) !== saved.current && !over.current) e.preventDefault(); }; addEventListener("beforeunload", warn); return () => removeEventListener("beforeunload", warn); }, []);
  useEffect(() => { if (start.replyTo || start.to) { text.current?.focus(); text.current?.setSelectionRange(0, 0); } }, [start]);

  // Partir ailleurs sans fermer (répondre à un autre message, ouvrir les réglages) ne perd pas les dernières frappes.
  useEffect(() => () => { save().then(refresh, () => {}); }, [save]);

  const send = async () => {
    if (busy) return;
    setBusy(true);
    setError(undefined);
    await chain.current;
    over.current = true;
    try {
      const r = await call<{ id: number; undoSeconds: number }>("POST", "/send", payload(now.current));
      sent(r.id, r.undoSeconds);
    } catch (e) { over.current = false; setError(e); setBusy(false); }
  };
  const leave = async () => {
    try { await save(); over.current = true; close(now.current.draft && now.current.draft !== start.draft ? "Brouillon enregistré." : undefined); } catch (e) { setError(e); }
  };
  const drop = async () => {
    await chain.current;
    over.current = true;
    try { if (now.current.draft) await call("POST", "/threads/actions", { action: "delete", threads: [], messages: [now.current.draft] }); close("Brouillon supprimé."); } catch (e) { over.current = false; setError(e); }
  };
  const add = async (files: Iterable<File>) => {
    for (const f of files) {
      setUploading((u) => [...u, f.name]);
      try {
        const r = await fetch("/api/uploads", { method: "POST", headers: { "content-type": "application/octet-stream", "x-file-name": encodeURIComponent(f.name), "x-file-type": f.type || "application/octet-stream" }, body: f });
        const data = await r.json();
        if (!r.ok) throw new ApiError(r.status, data.code, data.message);
        setDraft((d) => ({ ...d, attachments: [...d.attachments, { key: data.upload, name: data.name, size: data.size, ref: { upload: data.upload } }] }));
      } catch (e) { setError(e instanceof ApiError ? e : new Error(`« ${f.name} » n'a pas pu être envoyé.`)); }
      setUploading((u) => { const n = [...u]; n.splice(n.indexOf(f.name), 1); return n; });
    }
  };
  const key = (e: KeyboardEvent) => { if (e.key === "Enter" && (e.ctrlKey || e.metaKey)) { e.preventDefault(); void send(); } else if (e.key === "Escape" && !e.defaultPrevented) { e.preventDefault(); void leave(); } };

  return (
    <section className="compose" role="dialog" aria-label="Écrire un message" onKeyDown={key} onDragOver={(e) => e.preventDefault()} onDrop={(e) => { e.preventDefault(); void add(e.dataTransfer.files); }}>
      <header><h2>{draft.replyTo ? "Répondre" : draft.subject || "Nouveau message"}</h2><span className="muted" role="status">{state}</span><button className="quiet" onClick={leave} aria-label="Fermer et garder le brouillon" title="Fermer et garder le brouillon"><Icon name="close" /></button></header>
      <div className="fields">
        {settings.addresses.length > 1 && <label className="field"><span>De</span><select value={draft.from} onChange={(e) => change({ from: e.target.value })}>{settings.addresses.map((a) => <option key={a}>{a}</option>)}</select></label>}
        <Recipients name="À" value={draft.to} change={(to) => change({ to })} focus={!start.to} extra={!copies && <button type="button" className="link" onClick={() => setCopies(true)}>Copie</button>} />
        {copies && <><Recipients name="Copie" value={draft.cc} change={(cc) => change({ cc })} /><Recipients name="Copie cachée" value={draft.bcc} change={(bcc) => change({ bcc })} /></>}
        <label className="field"><span>Objet</span><input value={draft.subject} maxLength={500} onChange={(e) => change({ subject: e.target.value })} /></label>
      </div>
      <textarea ref={text} value={draft.text} onChange={(e) => change({ text: e.target.value })} aria-label="Message" />
      {(draft.attachments.length > 0 || uploading.length > 0) && <ul className="files">{draft.attachments.map((a) => <li key={a.key}><span className="file"><Icon name="clip" /><span>{a.name}</span><small>{size(a.size)}</small><button className="quiet" aria-label={`Retirer ${a.name}`} onClick={() => change({ attachments: draft.attachments.filter((x) => x !== a) })}><Icon name="close" /></button></span></li>)}{uploading.map((n, i) => <li key={`${n}${i}`}><span className="file muted">{n}…</span></li>)}</ul>}
      <ErrorText error={error} />
      <footer>
        <button className="primary" onClick={send} disabled={busy || uploading.length > 0}>{busy ? "Envoi…" : "Envoyer"}</button>
        <button onClick={() => picker.current!.click()}><Icon name="clip" />Joindre</button>
        <input ref={picker} type="file" multiple hidden aria-label="Fichiers à joindre" onChange={(e) => { void add([...e.target.files!]); e.target.value = ""; }} />
        <button className="quiet" onClick={drop} aria-label="Supprimer le brouillon" title="Supprimer le brouillon"><Icon name="trash" /></button>
      </footer>
    </section>
  );
}
const payload = (d: Draft) => ({ ...d, attachments: d.attachments.map((a) => a.ref) });
const content = (d: Draft) => JSON.stringify([d.from, d.to, d.cc, d.bcc, d.subject, d.text, d.attachments.map((a) => a.key)]);

/** Un champ d'adresses séparées par des virgules, qui propose la suite de ce qui est tapé. */
function Recipients({ name, value, change, focus, extra }: { name: string; value: string; change: (v: string) => void; focus?: boolean; extra?: React.ReactNode }) {
  const id = useId(), [found, setFound] = useState<Address[]>([]), [at, setAt] = useState(0), typed = useRef(false);
  useEffect(() => {
    const { token } = lastToken(value);
    if (!typed.current || token.length < 2) { setFound([]); return; }
    const stop = new AbortController(), t = setTimeout(() => call<Address[]>("GET", `/contacts${query({ q: token })}`, undefined, stop.signal).then((l) => { setFound(l); setAt(0); }, () => {}), 120);
    return () => { clearTimeout(t); stop.abort(); };
  }, [value]);
  const pick = (a: Address) => { typed.current = false; setFound([]); change(complete(value, a)); };
  const key = (e: KeyboardEvent) => {
    if (!found.length || e.ctrlKey || e.metaKey) return;
    if (e.key === "ArrowDown" || e.key === "ArrowUp") { e.preventDefault(); setAt((i) => (i + (e.key === "ArrowDown" ? 1 : found.length - 1)) % found.length); }
    else if (e.key === "Enter" || e.key === "Tab") { e.preventDefault(); pick(found[at]!); }
    else if (e.key === "Escape") { e.preventDefault(); setFound([]); }
  };
  return (
    <div className="field"><label htmlFor={id}>{name}</label>
      <input id={id} value={value} onChange={(e) => { typed.current = true; change(e.target.value); }} onKeyDown={key} onBlur={() => setFound([])} autoFocus={focus} autoComplete="off" role="combobox" aria-autocomplete="list" aria-expanded={found.length > 0} aria-controls={`${id}l`} aria-activedescendant={found.length ? `${id}${at}` : undefined} />
      {extra}
      <ul id={`${id}l`} role="listbox" aria-label="Propositions" hidden={!found.length}>{found.map((a, i) => <li key={a.email} id={`${id}${i}`} role="option" aria-selected={i === at} onMouseDown={(e) => { e.preventDefault(); pick(a); }}><b>{label(a)}</b>{a.name && <span>{a.email}</span>}</li>)}</ul>
    </div>
  );
}
