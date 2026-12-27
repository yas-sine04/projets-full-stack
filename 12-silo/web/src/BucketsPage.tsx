import { type FormEvent, useState } from "react";
import { size } from "./format";
import { call, ErrorText, go, Loaded, plural, useAction, useTitle } from "./lib";
import type { Bucket, Me } from "./types";

export function BucketsPage({ buckets, me }: { buckets: { data?: Bucket[]; error?: unknown }; me: Me }) {
  const { busy, error, run } = useAction();
  const [name, setName] = useState("");
  useTitle("Compartiments");
  const create = (e: FormEvent) => { e.preventDefault(); void run(async () => { await call("POST", "/buckets", { name }); go(`/-/c/${name}`); }); };
  return (
    <>
      <h1>Compartiments</h1>
      <Loaded from={buckets}>{(all) => all.length === 0 ? <p className="empty">{me.admin ? "Aucun compartiment. Créez le premier ci-dessous." : "Votre clé n'a accès à aucun compartiment."}</p> : (
        <table><thead><tr><th scope="col">Nom</th><th scope="col" className="number">Objets</th><th scope="col" className="number">Taille</th><th scope="col" className="wide">Historique</th></tr></thead>
          <tbody>{all.map((b) => <tr key={b.name}><td><a className="strong" href={`/-/c/${b.name}`}>{b.name}</a>{!b.write && <span className="muted"> lecture seule</span>}</td><td className="number">{b.objects.toLocaleString("fr-FR")}</td><td className="number">{size(b.bytes)}</td><td className="wide">{b.versioning === "ENABLED" ? "Conservé" : b.versioning === "SUSPENDED" ? "Suspendu" : "Non"}</td></tr>)}</tbody>
          <tfoot><tr><td>{plural(all.length, "compartiment")}</td><td className="number">{all.reduce((n, b) => n + b.objects, 0).toLocaleString("fr-FR")}</td><td className="number">{size(all.reduce((n, b) => n + b.bytes, 0))}</td><td className="wide" /></tr></tfoot></table>
      )}</Loaded>
      {me.admin && <form className="inline" onSubmit={create}><label>Nouveau compartiment<input value={name} onChange={(e) => setName(e.target.value)} required placeholder="nom-en-minuscules" autoComplete="off" spellCheck={false} /></label><button className="primary" disabled={busy}>Créer</button></form>}
      <ErrorText error={error} />
    </>
  );
}
