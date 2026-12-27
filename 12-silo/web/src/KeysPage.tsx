import { type FormEvent, useState } from "react";
import { date } from "./format";
import { call, ErrorText, Loaded, useAction, useData, useTitle } from "./lib";
import type { Bucket, Key, Me } from "./types";

export function KeysPage({ me, buckets }: { me: Me; buckets: Bucket[] }) {
  const keys = useData<Key[]>("/keys");
  const { busy, error, run } = useAction();
  const [editing, setEditing] = useState<string>();
  const [created, setCreated] = useState<{ id: string; secret: string }>();
  useTitle("Clés d'accès");
  return (
    <>
      <h1>Clés d'accès</h1>
      <p>Une clé par programme : chacune n'ouvre que ce qu'il lui faut, et se retire sans gêner les autres.</p>
      {created && <div className="secret" role="status"><p className="strong">Notez ce secret : il ne sera plus jamais montré.</p><dl><dt>Clé</dt><dd className="code">{created.id}</dd><dt>Secret</dt><dd className="code">{created.secret}</dd></dl><div><button onClick={() => setCreated(undefined)}>C'est noté</button></div></div>}
      <ErrorText error={error} />
      <Loaded from={keys}>{(all) => all.length === 0 ? <p className="empty">Aucune clé pour l'instant, hors la clé principale.</p> : <ul className="rows">{all.map((k) => (
        <li key={k.id}><div className="line"><div><h2>{k.name}</h2><p className="muted"><span className="code">{k.id}</span>, créée le {date(k.created)}</p>
          <p>{k.admin ? "Administration : tous les droits" : Object.keys(k.grants).length === 0 ? "Aucun droit" : Object.entries(k.grants).map(([b, r]) => `${b} (${r === "write" ? "lecture et écriture" : "lecture"})`).join(", ")}</p></div>
          <div className="row"><button aria-label={`Modifier ${k.name}`} onClick={() => setEditing(editing === k.id ? undefined : k.id)}>Modifier</button>{k.id !== me.id && <button disabled={busy} aria-label={`Supprimer ${k.name}`} onClick={() => { if (confirm(`Supprimer ${k.name} ? Les programmes qui l'utilisent s'arrêteront aussitôt.`)) void run(async () => { await call("DELETE", `/keys/${k.id}`); await keys.reload(); }); }}>Supprimer</button>}</div></div>
          {editing === k.id && <Form buckets={buckets} of={k} submit={async (body) => { await call("PUT", `/keys/${k.id}`, body); setEditing(undefined); await keys.reload(); }} />}</li>
      ))}</ul>}</Loaded>
      <section><h2>Nouvelle clé</h2><Form key={created?.id} buckets={buckets} submit={async (body) => { setCreated(await call("POST", "/keys", body)); await keys.reload(); scrollTo(0, 0); }} /></section>
    </>
  );
}

function Form({ buckets, of, submit }: { buckets: Bucket[]; of?: Key; submit: (body: object) => Promise<void> }) {
  const { busy, error, run } = useAction();
  const [admin, setAdmin] = useState(of?.admin ?? false);
  const [grants, setGrants] = useState<Record<string, string>>(of?.grants ?? {});
  const save = (e: FormEvent<HTMLFormElement>) => { e.preventDefault(); const name = new FormData(e.currentTarget).get("name"); void run(() => submit({ name, admin, grants: admin ? {} : Object.fromEntries(Object.entries(grants).filter(([, r]) => r)) })); };
  return (
    <form className="stack" onSubmit={save}>
      <label>Nom<input name="name" required maxLength={60} defaultValue={of?.name} placeholder="Sauvegarde de la base" autoComplete="off" /></label>
      <label className="check"><input type="checkbox" checked={admin} onChange={(e) => setAdmin(e.target.checked)} />Administration : tous les droits, console comprise</label>
      {!admin && buckets.length > 0 && <fieldset><legend>Droits</legend>{buckets.map((b) => <label key={b.name} className="days"><span>{b.name}</span><select value={grants[b.name] ?? ""} onChange={(e) => setGrants({ ...grants, [b.name]: e.target.value })}><option value="">Aucun</option><option value="read">Lecture</option><option value="write">Lecture et écriture</option></select></label>)}</fieldset>}
      <ErrorText error={error} />
      <div><button className="primary" disabled={busy}>{of ? "Enregistrer" : "Créer la clé"}</button></div>
    </form>
  );
}
