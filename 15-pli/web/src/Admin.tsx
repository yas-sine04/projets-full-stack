import { useState } from "react";
import { call, ErrorText, Loaded, plural, refresh, useAction, useData, useLocation } from "./lib";
import { type Me, size } from "./mail";
import { Form, Shell } from "./Settings";
import { Dialog } from "./ui";

const TABS = [["", "Comptes"], ["adresses", "Adresses"], ["domaines", "Domaines"], ["file", "Envois en attente"]] as const;

export function Admin({ me, signOut }: { me: Me; signOut: () => void }) {
  const tab = useLocation().pathname.split("/")[2] ?? "";
  return <Shell me={me} signOut={signOut} page="administration" title="Administration" tabs={TABS}>{tab === "adresses" ? <Aliases /> : tab === "domaines" ? <Domains /> : tab === "file" ? <Queue /> : <Accounts me={me} />}</Shell>;
}

type Account = { id: number; email: string; name: string; admin: boolean; size: number; messages: number };
function Accounts({ me }: { me: Me }) {
  const accounts = useData<Account[]>("/admin/accounts"), [reset, setReset] = useState<Account | null>(null), [remove, setRemove] = useState<Account | null>(null), { error, run } = useAction();
  return (
    <>
      <Loaded from={accounts}>{(l) => <ul className="rows">{l.map((a) => <li key={a.id}><span><b>{a.name}</b>{a.admin && <span className="tag">administre</span>}<small>{a.email}, {plural(a.messages, "message")}, {size(a.size)}</small></span><button onClick={() => setReset(a)} aria-label={`Changer le mot de passe de ${a.name}`}>Mot de passe</button>{a.email !== me.email && <button onClick={() => setRemove(a)} aria-label={`Supprimer ${a.name}`}>Supprimer</button>}</li>)}</ul>}</Loaded>
      <h2>Nouveau compte</h2>
      <Form action="Créer" done="Créé." submit={async (f, form) => { await call("POST", "/admin/accounts", { email: f.get("email"), name: f.get("name"), password: f.get("password"), admin: f.has("admin") }); form.reset(); refresh(); }}>
        <label>Nom<input name="name" required maxLength={100} autoComplete="off" /></label><label>Adresse<input name="email" type="email" required autoComplete="off" /></label>
        <label>Mot de passe provisoire<input name="password" required minLength={10} autoComplete="off" /></label><label className="switch"><input type="checkbox" name="admin" />Peut administrer</label>
      </Form>
      {reset && <Dialog title={`Mot de passe de ${reset.name}`} close={() => setReset(null)}><Form submit={async (f) => { await call("PUT", `/admin/accounts/${reset.id}/password`, { password: f.get("password") }); setReset(null); }}><label>Nouveau mot de passe<input name="password" required minLength={10} autoComplete="off" autoFocus /></label><p className="muted">Ses sessions seront fermées. Ses mots de passe d'application restent valables.</p></Form></Dialog>}
      {remove && <Dialog title={`Supprimer ${remove.name} ?`} close={() => setRemove(null)}><p>Son courrier ({plural(remove.messages, "message")}) sera supprimé pour de bon.</p><ErrorText error={error} /><p className="row"><button className="danger" onClick={() => run(async () => { await call("DELETE", `/admin/accounts/${remove.id}`); refresh(); setRemove(null); })}>Supprimer le compte</button><button onClick={() => setRemove(null)}>Annuler</button></p></Dialog>}
    </>
  );
}

function Aliases() {
  const aliases = useData<{ address: string; account: number; email: string }[]>("/admin/aliases"), accounts = useData<Account[]>("/admin/accounts"), { error, run } = useAction();
  return (
    <>
      <p className="muted">Une adresse de plus pour un compte. Donnée à plusieurs comptes, elle les atteint tous. « @exemple.fr » reçoit tout ce qui n'a pas de destinataire dans ce domaine.</p>
      <Loaded from={aliases}>{(l) => l.length ? <ul className="rows">{l.map((a) => <li key={a.address + a.account}><span><b>{a.address}</b><small>arrive chez {a.email}</small></span><button onClick={() => run(() => call("DELETE", `/admin/aliases/${encodeURIComponent(a.address)}/${a.account}`).then(refresh))} aria-label={`Supprimer ${a.address} vers ${a.email}`}>Supprimer</button></li>)}</ul> : <p>Aucune adresse supplémentaire.</p>}</Loaded>
      <ErrorText error={error} />
      <h2>Nouvelle adresse</h2>
      <Form action="Ajouter" done="Ajoutée." submit={async (f, form) => { await call("POST", "/admin/aliases", { address: f.get("address"), account: Number(f.get("account")) }); form.reset(); refresh(); }}><label>Adresse<input name="address" required autoComplete="off" /></label><label>Arrive chez<select name="account" required>{accounts.data?.map((a) => <option key={a.id} value={a.id}>{a.email}</option>)}</select></label></Form>
    </>
  );
}

type Dns = { type: string; name: string; value: string; why: string; found: string[]; state: "ok" | "missing" | "different" | "unknown" };
const STATES = { ok: "Publié", missing: "À publier", different: "Différent", unknown: "DNS injoignable" };
function Domains() {
  const domains = useData<{ name: string; accounts: number }[]>("/admin/domains"), [open, setOpen] = useState<string | null>(null), { error, run } = useAction();
  return (
    <>
      <Loaded from={domains}>{(l) => l.length ? <ul className="rows">{l.map((d) => <li key={d.name}><span><b>{d.name}</b><small>{plural(d.accounts, "compte")}</small></span><button onClick={() => setOpen(open === d.name ? null : d.name)} aria-expanded={open === d.name}>DNS de {d.name}</button>{!d.accounts && <button onClick={() => run(() => call("DELETE", `/admin/domains/${d.name}`).then(refresh))} aria-label={`Supprimer ${d.name}`}>Supprimer</button>}</li>)}</ul> : <p>Aucun domaine.</p>}</Loaded>
      <ErrorText error={error} />
      {open && <Records domain={open} />}
      <h2>Nouveau domaine</h2>
      <Form action="Ajouter" done="Ajouté. Publiez maintenant ses enregistrements DNS." submit={async (f, form) => { await call("POST", "/admin/domains", { name: f.get("name") }); setOpen(String(f.get("name")).trim().toLowerCase()); form.reset(); refresh(); }}><label>Nom<input name="name" required placeholder="exemple.fr" autoComplete="off" /></label></Form>
    </>
  );
}
function Records({ domain }: { domain: string }) {
  const records = useData<Dns[]>(`/admin/domains/${domain}/dns`), [copied, setCopied] = useState("");
  return (
    <section className="dns" aria-label={`DNS de ${domain}`}>
      <Loaded from={records}>{(l) => <ol>{l.map((r) => <li key={r.name + r.type}><p><b>{r.type}</b> <code>{r.name}</code> <span className={`tag ${r.state}`}>{STATES[r.state]}</span></p><p className="muted">{r.why}</p><pre>{r.value}</pre>{r.state === "different" && <p className="muted">Trouvé : {r.found.join(" ; ")}</p>}<button onClick={() => navigator.clipboard.writeText(r.value).then(() => setCopied(r.name + r.type), () => {})} aria-label={`Copier la valeur de ${r.name}`}>{copied === r.name + r.type ? "Copié" : "Copier"}</button></li>)}</ol>}</Loaded>
      <button onClick={records.reload}>Vérifier de nouveau</button>
    </section>
  );
}

function Queue() {
  const queue = useData<{ id: number; sender: string; recipient: string; created: number; next: number; attempts: number; error: string | null }[]>("/admin/queue"), { error, run } = useAction();
  return (
    <>
      <p className="muted">Ce que les serveurs d'en face n'ont pas encore accepté. Au bout de trois jours, la personne reçoit un avis.</p>
      <Loaded from={queue}>{(l) => l.length ? <ul className="rows">{l.map((q) => <li key={q.id}><span><b>{q.recipient}</b><small>de {q.sender || "réponse automatique"}, {plural(q.attempts, "essai")}, prochain à {new Date(q.next).toLocaleTimeString("fr-FR", { hour: "2-digit", minute: "2-digit" })}{q.error && <>. {q.error}</>}</small></span><button onClick={() => run(() => call("POST", `/admin/queue/${q.id}/retry`).then(() => setTimeout(refresh, 1000)))} aria-label={`Réessayer ${q.recipient}`}>Réessayer</button><button onClick={() => run(() => call("DELETE", `/admin/queue/${q.id}`).then(refresh))} aria-label={`Abandonner ${q.recipient}`}>Abandonner</button></li>)}</ul> : <p>Tout est parti.</p>}</Loaded>
      <ErrorText error={error} />
    </>
  );
}
