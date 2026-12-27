import type { FormEvent } from "react";
import { call, ErrorText, go, Loaded, useAction, useData, useTitle } from "./lib";
import { type Account, type Context, type Role, ROLES } from "./types";

interface Member { id: number; name: string; email: string; role: Role }

export function SettingsPage({ book, reload, account }: Context & { account: Account }) {
  const members = useData<Member[]>(`/books/${book.id}/members`);
  const info = useAction(), people = useAction(), years = useAction(), removal = useAction();
  const owner = book.role === "OWNER";
  useTitle(`Réglages, ${book.name}`);
  const set = (email: unknown, role: unknown) => people.run(async () => { await call("PUT", `/books/${book.id}/members`, { email, role }); await members.reload(); });
  return (
    <>
      {owner && <section><h2>Identité</h2><form className="row" onSubmit={(e: FormEvent<HTMLFormElement>) => { e.preventDefault(); const body = Object.fromEntries(new FormData(e.currentTarget)); void info.run(async () => { await call("PATCH", `/books/${book.id}`, body); await reload(); }); }}>
        <label>Nom<input name="name" defaultValue={book.name} required maxLength={100} autoComplete="off" /></label><label>SIREN<input name="siren" defaultValue={book.siren ?? ""} inputMode="numeric" placeholder="9 chiffres" autoComplete="off" /></label><button disabled={info.busy}>Enregistrer</button></form><ErrorText error={info.error} /></section>}
      <section><h2>Personnes</h2>
        <Loaded from={members}>{(all) => <ul className="rows">{all.map((m) => (
          <li key={m.id} className="line"><div><span className="strong">{m.name}</span><p className="meta">{m.email}</p></div><div className="row">
            {owner && m.role !== "OWNER" ? <select aria-label={`Rôle de ${m.name}`} value={m.role} disabled={people.busy} onChange={(e) => void set(m.email, e.target.value)}><option value="READER">{ROLES.READER}</option><option value="EDITOR">{ROLES.EDITOR}</option></select> : <span className="muted">{ROLES[m.role]}</span>}
            {m.role !== "OWNER" && (owner || m.id === account.id) && <button disabled={people.busy} aria-label={m.id === account.id ? "Quitter cette comptabilité" : `Retirer ${m.name}`} onClick={() => void people.run(async () => { await call("DELETE", `/books/${book.id}/members/${m.id}`); if (m.id === account.id) go("/"); else await members.reload(); })}>{m.id === account.id ? "Quitter" : "Retirer"}</button>}
          </div></li>
        ))}</ul>}</Loaded>
        {owner && <form className="row" onSubmit={(e) => { e.preventDefault(); const element = e.currentTarget; const form = new FormData(element); void set(form.get("email"), form.get("role")).then((done) => { if (done) element.reset(); }); }}>
          <label>Adresse e-mail<input name="email" type="email" required autoComplete="off" /></label><label>Permission<select name="role"><option value="READER">{ROLES.READER}</option><option value="EDITOR">{ROLES.EDITOR}</option></select></label><button disabled={people.busy}>Ajouter</button></form>}
        <ErrorText error={people.error} />
      </section>
      {book.role !== "READER" && <section><h2>Exercices</h2><p>Le suivant est créé à la clôture. Vous pouvez l'ouvrir avant, pour commencer à saisir.</p><div><button disabled={years.busy} onClick={() => void years.run(async () => { const { id } = await call<{ id: number }>("POST", `/books/${book.id}/years`); await reload(); go(`/b/${book.id}/ecritures?annee=${id}`); })}>Ouvrir l'exercice suivant</button></div><ErrorText error={years.error} /></section>}
      {owner && <section><h2>Supprimer</h2><p>Possible seulement si rien n'a été validé : la loi demande de garder une comptabilité dix ans.</p><div><button className="danger" disabled={removal.busy} onClick={() => { if (confirm(`Supprimer « ${book.name} » ?`)) void removal.run(async () => { await call("DELETE", `/books/${book.id}`); go("/"); }); }}>Supprimer cette comptabilité</button></div><ErrorText error={removal.error} /></section>}
    </>
  );
}
