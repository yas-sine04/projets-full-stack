import { type FormEvent, useEffect, useState } from "react";
import { format, moment, since } from "./format";
import { call, ErrorText, Loaded, plural, useAction, useData, useTitle } from "./lib";

interface Target { id: string; job: string; url: string; seconds: number; labels: Record<string, string>; status: { up: boolean; at: number; millis: number; samples: number; error: string | null } | null }

export function SourcesPage() {
  const list = useData<Target[]>("/targets");
  const { busy, error, run } = useAction();
  useTitle("Sources");
  useEffect(() => { const t = setInterval(() => void list.reload(), 5000); return () => clearInterval(t); }, [list.reload]);
  const add = (e: FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    const form = e.currentTarget, f = new FormData(form), labels: Record<string, string> = {};
    for (const pair of String(f.get("labels")).split(",")) { const i = pair.indexOf("="); if (i > 0) labels[pair.slice(0, i).trim()] = pair.slice(i + 1).trim(); }
    void run(async () => { await call("POST", "/targets", { job: f.get("job"), url: f.get("url"), seconds: Number(f.get("seconds")), labels, bearer: f.get("bearer") }); form.reset(); await list.reload(); });
  };
  return (
    <main id="contenu" tabIndex={-1} className="page">
      <h1>Sources</h1>
      <p>Pouls relève lui-même les adresses qui publient des mesures au format Prometheus, souvent <code>/metrics</code>.</p>
      <Loaded from={list}>{(all) => all.length > 0 && <ul className="rows">{all.map((t) => <li key={t.id}><div><p><span className="strong">{t.job}</span> {t.status && <span className={`badge ${t.status.up ? "good" : "critical"}`}><i aria-hidden="true">{t.status.up ? "✓" : "■"}</i>{t.status.up ? "Répond" : "Ne répond pas"}</span>}</p><p className="muted">{t.url}, toutes les {t.seconds} s{Object.entries(t.labels).map(([k, v]) => `, ${k}=${v}`).join("")}</p>
        {t.status ? t.status.error ? <p className="error">{t.status.error}</p> : <p className="muted">{plural(t.status.samples, "mesure")} en {t.status.millis} ms, il y a {since(Date.now() - t.status.at)}</p> : <p className="muted">Premier relevé en cours</p>}</div>
        <button disabled={busy} aria-label={`Retirer ${t.job}`} onClick={() => { if (confirm(`Ne plus relever ${t.url} ? Les mesures passées restent.`)) void run(async () => { await call("DELETE", `/targets/${t.id}`); await list.reload(); }); }}>Retirer</button></li>)}</ul>}</Loaded>
      <section><h2>Ajouter une adresse à relever</h2>
        <form className="stack" onSubmit={add}><div className="fields"><label>Nom<input name="job" required maxLength={80} placeholder="boutique" /></label><label className="grow">Adresse<input name="url" type="url" required placeholder="http://192.168.1.10:9100/metrics" /></label><label>Relever toutes les<select name="seconds" defaultValue="15"><option value="5">5 secondes</option><option value="15">15 secondes</option><option value="30">30 secondes</option><option value="60">1 minute</option></select></label></div>
          <div className="fields"><label className="grow">Étiquettes à ajouter (facultatif)<input name="labels" placeholder="lieu=paris, equipe=web" /></label><label>Jeton à présenter (facultatif)<input name="bearer" autoComplete="off" /></label></div>
          <ErrorText error={error} /><div><button className="primary" disabled={busy}>Ajouter</button></div></form></section>
      <section><h2>Recevoir des mesures</h2><p>Pour une tâche qui ne dure pas, ou un réseau que Pouls ne peut pas joindre. Il faut un <a href="/reglages">jeton d'envoi</a>.</p>
        <pre tabIndex={0}><code>{`echo 'sauvegarde_octets 48200000' | curl --data-binary @- \\
  -H 'Authorization: Bearer JETON' \\
  '${location.origin}/api/v1/import?job=sauvegarde'`}</code></pre>
        <p>Un Prometheus existant peut aussi tout recopier ici :</p>
        <pre tabIndex={0}><code>{`remote_write:
  - url: ${location.origin}/api/v1/write
    authorization: { credentials: JETON }`}</code></pre></section>
    </main>
  );
}

interface Storage { stats: { series: number; samples: number; journal: number; blocks: number; files: number; oldest: number; refused: number; damaged: number }; retentionDays: number }

export function SettingsPage() {
  const tokens = useData<{ id: string; name: string; write: boolean; createdAt: number }[]>("/tokens"), storage = useData<Storage>("/storage");
  const { busy, error, run } = useAction();
  const [made, setMade] = useState<string>();
  const [copied, setCopied] = useState(false);
  useTitle("Réglages");
  return (
    <main id="contenu" tabIndex={-1} className="page">
      <h1>Réglages</h1>
      <h2>Jetons</h2><p>Un jeton d'envoi permet d'écrire des mesures. Un jeton de lecture permet de les consulter, par exemple depuis Grafana : ajoutez une source « Prometheus » avec l'adresse <code>{location.origin}</code> et l'en-tête <code>Authorization: Bearer JETON</code>.</p>
      {made && <div className="once" role="status"><p className="strong">Notez ce jeton, il ne sera plus montré.</p><div className="inline"><label className="grow">Jeton<input readOnly value={made} onFocus={(e) => e.target.select()} /></label><button onClick={() => void navigator.clipboard?.writeText(made).then(() => setCopied(true))}>{copied ? "Copié" : "Copier"}</button><button onClick={() => { setMade(undefined); setCopied(false); }}>C'est noté</button></div></div>}
      <Loaded from={tokens}>{(all) => all.length > 0 && <ul className="rows">{all.map((t) => <li key={t.id}><div><p className="strong">{t.name}</p><p className="muted">{t.write ? "Envoi" : "Lecture"}, créé le {moment(t.createdAt)}</p></div><button disabled={busy} aria-label={`Supprimer ${t.name}`} onClick={() => { if (confirm(`Supprimer le jeton ${t.name} ? Les programmes qui l'utilisent seront refusés.`)) void run(async () => { await call("DELETE", `/tokens/${t.id}`); await tokens.reload(); }); }}>Supprimer</button></li>)}</ul>}</Loaded>
      <form className="inline" onSubmit={(e) => { e.preventDefault(); const form = e.currentTarget, f = new FormData(form); void run(async () => { setMade((await call<{ token: string }>("POST", "/tokens", { name: f.get("name"), write: f.get("kind") === "write" })).token); form.reset(); await tokens.reload(); }); }}><label>Nom<input name="name" required maxLength={80} placeholder="Grafana" /></label><label>Permet de<select name="kind"><option value="read">Lire les mesures</option><option value="write">Envoyer des mesures</option></select></label><button disabled={busy}>Créer un jeton</button></form>
      <ErrorText error={error} />
      <h2>Stockage</h2>
      <Loaded from={storage}>{({ stats: s, retentionDays }) => <>
        {s.damaged > 0 && <p className="error">{plural(s.damaged, "bloc")} illisible, mis de côté dans le dossier des données (fichiers .abime).</p>}
        <dl><div><dt>Séries suivies en ce moment</dt><dd>{format(s.series, "")}</dd></div><div><dt>Mesures gardées</dt><dd>{format(s.samples, "")}</dd></div><div><dt>Place occupée</dt><dd>{format(s.blocks + s.journal, "bytes")}</dd></div><div><dt>Octets par mesure, une fois rangée</dt><dd>{s.blocks && s.samples ? format(s.blocks / s.samples, "") : "–"}</dd></div><div><dt>Plus ancienne mesure</dt><dd>{s.oldest ? moment(s.oldest) : "–"}</dd></div><div><dt>Durée de conservation</dt><dd>{plural(retentionDays, "jour")}</dd></div><div><dt>Mesures refusées depuis le démarrage</dt><dd>{format(s.refused, "")}</dd></div></dl></>}</Loaded>
    </main>
  );
}
