import { type DragEvent, useEffect, useRef, useState } from "react";
import { crumbs, date, extension, lastPart, size, uploadKey } from "./format";
import { ApiError, call, ErrorText, go, Loaded, query, useAction, useData, useLocation, useTitle } from "./lib";
import type { Bucket, Entry, Me, StoredObject, Version } from "./types";

interface Listing { entries: Entry[]; next: string | null }
interface Sending { key: string; done: number; total: number; error?: string }

const link = async (body: Record<string, unknown>) => (await call<{ url: string }>("POST", "/link", body)).url;

/** Envoie un fichier directement par S3, avec un lien signé. XMLHttpRequest, car fetch ne dit pas où en est l'envoi. */
async function send(bucket: string, key: string, file: File, progress: (done: number) => void) {
  const url = await link({ bucket, key, method: "PUT", seconds: 3600 });
  await new Promise<void>((resolve, reject) => {
    const request = new XMLHttpRequest();
    request.upload.onprogress = (e) => progress(e.loaded);
    request.onload = () => (request.status === 200 ? resolve() : reject(new ApiError(request.status, "", request.responseXML?.querySelector("Message")?.textContent ?? "L'envoi a été refusé.")));
    request.onerror = () => reject(new ApiError(0, "", "L'envoi a été interrompu."));
    request.open("PUT", url);
    request.send(file);
  });
}

export function BucketPage({ bucket, me, changed }: { bucket: Bucket; me: Me; changed: () => Promise<void> }) {
  const { searchParams } = useLocation();
  const prefix = searchParams.get("dossier") ?? "", chosen = searchParams.get("objet"), deleted = searchParams.get("supprimes") === "oui";
  const at = (values: Record<string, string | null>) => `/-/c/${bucket.name}${query({ dossier: prefix, supprimes: deleted ? "oui" : "", ...values })}`;
  const list = useData<Listing>(`/objects${query({ bucket: bucket.name, prefix, deleted: deleted ? "true" : "" })}`);
  const [more, setMore] = useState<{ from: string; entries: Entry[]; next: string | null }>();
  const [sending, setSending] = useState<Sending[]>([]);
  const [over, setOver] = useState(false);
  const { busy, error, run } = useAction();
  const files = useRef<HTMLInputElement>(null);
  useTitle(chosen ? lastPart(chosen) : bucket.name);
  useEffect(() => setMore(undefined), [prefix, deleted, list.data]);

  async function upload(chosenFiles: File[]) {
    const items = chosenFiles.map((f) => ({ file: f, key: uploadKey(prefix, f) }));
    setSending(items.map((i) => ({ key: i.key, done: 0, total: i.file.size })));
    const set = (key: string, change: Partial<Sending>) => setSending((all) => all.map((s) => (s.key === key ? { ...s, ...change } : s)));
    let failed = false;
    const queue = [...items];
    // Trois à la fois : assez pour occuper la connexion, sans l'étouffer.
    await Promise.all(Array.from({ length: 3 }, async () => {
      for (let i = queue.shift(); i; i = queue.shift()) {
        const { key, file } = i;
        try { await send(bucket.name, key, file, (done) => set(key, { done })); set(key, { done: file.size }); } catch (e) { failed = true; set(key, { error: e instanceof Error ? e.message : "Échec" }); }
      }
    }));
    if (!failed) setSending([]);
    await Promise.all([list.reload(), changed()]);
  }
  function drop(e: DragEvent) {
    e.preventDefault();
    setOver(false);
    // Un dossier déposé arrive comme un faux fichier vide : autant ne pas l'envoyer.
    const dropped = [...e.dataTransfer.items].filter((i) => i.webkitGetAsEntry()?.isFile !== false).map((i) => i.getAsFile()).filter((f) => f !== null);
    if (bucket.write && dropped.length) void upload(dropped);
  }

  const entries = [...(list.data?.entries ?? []), ...(more?.entries ?? [])], next = more ? more.next : list.data?.next;
  const total = sending.reduce((n, s) => n + s.total, 0), done = sending.reduce((n, s) => n + s.done, 0), failures = sending.filter((s) => s.error);
  return (
    <div onDragOver={(e) => { if (bucket.write && e.dataTransfer.types.includes("Files")) { e.preventDefault(); setOver(true); } }} onDragLeave={(e) => { if (!e.currentTarget.contains(e.relatedTarget as Node)) setOver(false); }} onDrop={drop} className={over ? "browse over" : "browse"}>
      <div className="line"><h1>{bucket.name}</h1>
        <div className="row">{bucket.write && <label className="button primary file">Envoyer des fichiers<input ref={files} type="file" multiple onChange={(e) => { const f = [...e.target.files!]; e.target.value = ""; if (f.length) void upload(f); }} /></label>}{me.admin && <a className="button" href={`/-/c/${bucket.name}/reglages`}>Réglages</a>}</div></div>
      <div className="line"><nav className="path" aria-label="Dossier">{[{ name: "Racine", prefix: "" }, ...crumbs(prefix)].map((c, i, all) => i === all.length - 1 ? <span key={c.prefix} aria-current="page">{c.name}</span> : <span key={c.prefix}><a href={at({ dossier: c.prefix })}>{c.name}</a> / </span>)}</nav>
        {bucket.versioning !== "OFF" && <label className="check"><input type="checkbox" checked={deleted} onChange={(e) => go(at({ objet: chosen, supprimes: e.target.checked ? "oui" : null }))} />Montrer les objets supprimés</label>}</div>
      {sending.length > 0 && <div className="sending" role="status">{failures.length === 0 ? <><progress max={total || 1} value={done} aria-label="Envoi" /><p>{sending.length > 1 ? `${sending.length} fichiers` : lastPart(sending[0]!.key)}, {size(done)} sur {size(total)}</p></> : <>{failures.map((f) => <p key={f.key} className="error">{f.key} : {f.error}</p>)}<div><button onClick={() => setSending([])}>Fermer</button></div></>}</div>}
      <div className={chosen ? "split" : undefined}>
        <Loaded from={list}>{() => entries.length === 0 ? <p className="empty">{prefix ? "Ce dossier est vide." : "Ce compartiment est vide."}{bucket.write && " Déposez des fichiers ici, ou utilisez le bouton « Envoyer des fichiers »."}</p> : (
          <div><table><thead><tr><th scope="col">Nom</th><th scope="col" className="number">Taille</th><th scope="col" className="wide">Modifié</th></tr></thead>
            <tbody>{entries.map((e) => e.id === undefined ? <tr key={e.key}><td colSpan={3}><a className="strong folder" href={at({ dossier: e.key })}>{lastPart(e.key)}/</a></td></tr>
              : <tr key={e.key} className={e.key === chosen ? "chosen" : undefined}><td><a className={e.deleted ? "gone" : undefined} aria-current={e.key === chosen ? "true" : undefined} href={at({ objet: e.key })}>{e.key.slice(prefix.length) || "(sans nom)"}</a>{e.deleted && <span className="muted"> supprimé</span>}</td><td className="number">{e.deleted ? "" : size(e.size!)}</td><td className="wide">{date(e.time!)}</td></tr>)}</tbody></table>
            {next && <p className="next"><button disabled={busy} onClick={() => void run(async () => { const page = await call<Listing>("GET", `/objects${query({ bucket: bucket.name, prefix, after: next })}`); setMore({ from: next, entries: [...(more?.entries ?? []), ...page.entries], next: page.next }); })}>Afficher la suite</button></p>}<ErrorText error={error} /></div>
        )}</Loaded>
        {chosen && <ObjectPanel key={chosen} bucket={bucket} name={chosen} close={() => go(at({ objet: null }))} changed={async () => { await Promise.all([list.reload(), changed()]); }} />}
      </div>
    </div>
  );
}

const IMAGES = new Set(["png", "jpg", "jpeg", "gif", "webp", "avif", "svg"]);
const DURATIONS = [[3600, "1 heure"], [86400, "1 jour"], [604800, "7 jours"]] as const;

function ObjectPanel({ bucket, name, close, changed }: { bucket: Bucket; name: string; close: () => void; changed: () => Promise<void> }) {
  const object = useData<StoredObject>(`/object${query({ bucket: bucket.name, key: name })}`);
  const { busy, error, run } = useAction();
  const [picture, setPicture] = useState<string>();
  const [share, setShare] = useState<string>();
  const [seconds, setSeconds] = useState<number>(86400);
  const [copied, setCopied] = useState(false);
  const etag = object.data && !object.data.deleted ? object.data.etag : null;
  useEffect(() => {
    if (!etag || !IMAGES.has(extension(name)) || object.data!.size > 20 << 20) { setPicture(undefined); return; }
    let current = true;
    link({ bucket: bucket.name, key: name }).then((url) => current && setPicture(url)).catch(() => {});
    return () => { current = false; };
  }, [etag, bucket.name, name]); // eslint-disable-line react-hooks/exhaustive-deps
  const download = (version?: string) => run(async () => { location.assign(await link({ bucket: bucket.name, key: name, version, download: true })); });
  const history = bucket.versioning !== "OFF" || (object.data?.versions.length ?? 0) > 1;
  const act = (action: () => Promise<unknown>, gone = false) => run(async () => { await action(); if (gone) close(); else await object.reload(); await changed(); });
  const remove = (v: Version | undefined, last: boolean) => act(() => call("POST", "/delete", { bucket: bucket.name, key: name, version: v?.id }), last);
  return (
    <aside aria-label="Objet choisi">
      <div className="line"><h2>{lastPart(name)}</h2><button onClick={close} aria-label="Fermer le détail">Fermer</button></div>
      <Loaded from={object}>{(o) => (
        <>
          {picture && <a className="picture" href={picture} target="_blank" rel="noreferrer"><img src={picture} alt={`Aperçu de ${lastPart(name)}`} /></a>}
          {o.deleted ? <p>Supprimé le {date(o.time)}. Une ancienne version peut être remise.</p> : (
            <>
              <dl><dt>Taille</dt><dd>{size(o.size)}</dd><dt>Modifié</dt><dd>{date(o.time)}</dd><dt>Type</dt><dd>{o.type ?? "Inconnu"}</dd>
                {Object.entries(o.headers).map(([k, v]) => <Pair key={k} name={k.replace("x-amz-meta-", "")} value={v} />)}{Object.entries(o.tags).map(([k, v]) => <Pair key={`t${k}`} name={`Étiquette ${k}`} value={v} />)}
                <dt>Empreinte</dt><dd className="code">{o.etag}</dd></dl>
              <div className="row"><button className="primary" disabled={busy} onClick={() => void download()}>Télécharger</button>{bucket.write && <button disabled={busy} onClick={() => { if (history || confirm(`Supprimer définitivement ${lastPart(name)} ?`)) void remove(undefined, !history); }}>Supprimer</button>}</div>
              <form className="inline" onSubmit={(e) => { e.preventDefault(); setCopied(false); void run(async () => setShare(location.origin + (await link({ bucket: bucket.name, key: name, seconds })))); }}>
                <label>Lien de partage valable<select value={seconds} onChange={(e) => { setSeconds(Number(e.target.value)); setShare(undefined); }}>{DURATIONS.map(([s, n]) => <option key={s} value={s}>{n}</option>)}</select></label><button disabled={busy}>Créer le lien</button></form>
              {share && <div className="share"><label>Lien<input readOnly value={share} onFocus={(e) => e.target.select()} /></label><button onClick={() => void navigator.clipboard?.writeText(share).then(() => setCopied(true))}>{copied ? "Copié" : "Copier"}</button></div>}
            </>
          )}
          <ErrorText error={error} />
          {history && <><h3>Historique</h3><ol className="history">{o.versions.map((v, i) => (
            <li key={v.id}><div><span className="strong">{v.deleted ? "Suppression" : size(v.size)}</span>{i === 0 && <span className="muted"> actuelle</span>}<p className="muted">{date(v.time)}</p></div>
              <div className="row">{!v.deleted && i > 0 && <button className="small" disabled={busy} onClick={() => void download(v.id)}>Télécharger</button>}{bucket.write && !v.deleted && i > 0 && <button className="small" disabled={busy} onClick={() => void act(() => call("POST", "/restore", { bucket: bucket.name, key: name, version: v.id }))}>Remettre</button>}
                {bucket.write && <button className="small" disabled={busy} onClick={() => { if (confirm("Effacer définitivement cette version ?")) void remove(v, o.versions.length === 1); }}>Effacer</button>}</div></li>
          ))}</ol></>}
        </>
      )}</Loaded>
    </aside>
  );
}

const Pair = ({ name, value }: { name: string; value: string }) => <><dt>{name}</dt><dd>{value}</dd></>;
