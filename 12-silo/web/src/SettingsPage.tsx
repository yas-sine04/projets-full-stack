import { type FormEvent, useState } from "react";
import { call, ErrorText, go, useAction, useTitle } from "./lib";
import type { Bucket, Rule } from "./types";

const LIMITS = [["days", "Supprimer les objets après"], ["oldVersionDays", "Effacer les anciennes versions après"], ["uploadDays", "Abandonner les envois inachevés après"]] as const;

export function SettingsPage({ bucket, reload }: { bucket: Bucket; reload: () => Promise<void> }) {
  const { busy, error, run } = useAction();
  const removal = useAction();
  const [rules, setRules] = useState<Rule[]>(bucket.rules);
  const [saved, setSaved] = useState(false);
  useTitle(`Réglages de ${bucket.name}`);
  const save = (body: object) => run(async () => { setSaved(false); await call("PUT", `/buckets/${bucket.name}`, body); await reload(); setSaved(true); });
  const set = (at: number, change: Partial<Rule>) => { setSaved(false); setRules(rules.map((r, i) => (i === at ? { ...r, ...change } : r))); };
  return (
    <>
      <p><a href={`/-/c/${bucket.name}`}>Retour à {bucket.name}</a></p>
      <h1>Réglages</h1>
      <section><h2>Historique</h2>
        <p>{bucket.versioning === "ENABLED" ? "Chaque version remplacée ou supprimée est conservée et peut être remise." : bucket.versioning === "SUSPENDED" ? "Suspendu : les anciennes versions restent, les nouvelles ne sont plus conservées." : "Un objet remplacé ou supprimé est perdu. Une fois l'historique activé, il pourra être suspendu, mais plus retiré."}</p>
        <div><button disabled={busy} onClick={() => void save({ versioning: bucket.versioning === "ENABLED" ? "SUSPENDED" : "ENABLED" })}>{bucket.versioning === "ENABLED" ? "Suspendre l'historique" : "Conserver l'historique"}</button></div></section>
      <section><h2>Nettoyage automatique</h2>
        <form className="stack" onSubmit={(e: FormEvent) => { e.preventDefault(); void save({ rules }); }}>
          {rules.map((r, at) => (
            <fieldset key={at}><legend>Règle {at + 1}</legend>
              <label>Pour les objets dont le nom commence par<input value={r.prefix ?? ""} onChange={(e) => set(at, { prefix: e.target.value })} placeholder="Vide : tous les objets" spellCheck={false} /></label>
              {LIMITS.map(([field, name]) => <label key={field} className="days"><span>{name}</span><span><input type="number" min={1} max={36500} value={r[field] || ""} onChange={(e) => set(at, { [field]: e.target.value ? Number(e.target.value) : 0 })} /> jours</span></label>)}
              <div><button type="button" onClick={() => { setSaved(false); setRules(rules.filter((_, i) => i !== at)); }}>Retirer la règle {at + 1}</button></div></fieldset>
          ))}
          <div className="row"><button type="button" onClick={() => setRules([...rules, { prefix: "", days: 0, oldVersionDays: 0, uploadDays: 7 }])}>Ajouter une règle</button><button className="primary" disabled={busy}>Enregistrer les règles</button></div>
        </form>
        <ErrorText error={error} />{saved && <p role="status" className="done">Enregistré.</p>}</section>
      <section><h2>Supprimer le compartiment</h2><p>Il doit être vide, anciennes versions comprises.</p><ErrorText error={removal.error} />
        <div><button disabled={removal.busy} onClick={() => { if (confirm(`Supprimer ${bucket.name} ?`)) void removal.run(async () => { await call("DELETE", `/buckets/${bucket.name}`); go("/-/"); }); }}>Supprimer {bucket.name}</button></div></section>
    </>
  );
}
