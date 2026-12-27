import { type FormEvent, useState } from "react";
import { EventList, Section } from "./Account";
import { call, ErrorText, Loaded, plural, useAction, useData, useTitle } from "./lib";
import { day, type Event } from "./words";

interface Person { id: string; name: string; email: string; admin: boolean; disabled: boolean; groups: string[]; second: boolean; pending: boolean; seenAt: number | null }
interface Group { id: string; name: string; members: number }

/** Une valeur montrée une seule fois. */
function Once({ title, values, close }: { title: string; values: [string, string][]; close: () => void }) {
  const [copied, setCopied] = useState<string>();
  return <div className="note" role="status"><p className="strong">{title}</p>{values.map(([name, value]) => <div key={name} className="copy"><label>{name}<input readOnly value={value} onFocus={(e) => e.target.select()} /></label><button onClick={() => void navigator.clipboard?.writeText(value).then(() => setCopied(name))}>{copied === name ? "Copié" : "Copier"}</button></div>)}<div><button className="primary" onClick={close}>C'est noté</button></div></div>;
}

function GroupChoice({ groups, chosen, change }: { groups: Group[]; chosen: string[]; change: (names: string[]) => void }) {
  return <>{groups.map((g) => <label key={g.id} className="check"><input type="checkbox" checked={chosen.includes(g.name)} onChange={(e) => change(e.target.checked ? [...chosen, g.name] : chosen.filter((n) => n !== g.name))} />{g.name}</label>)}</>;
}

export function PeoplePage({ me }: { me: string }) {
  const people = useData<Person[]>("/admin/users"), groups = useData<Group[]>("/admin/groups");
  const { busy, error, run } = useAction();
  const [editing, setEditing] = useState<string>();
  const [link, setLink] = useState<{ name: string; url: string }>();
  useTitle("Personnes");
  const reload = async () => { await Promise.all([people.reload(), groups.reload()]); };
  const act = (action: () => Promise<unknown>) => void run(async () => { await action(); await reload(); });
  return (
    <>
      <h1>Personnes</h1>
      {link && <Once title={`Remettez ce lien à ${link.name}. Il sert une seule fois.`} values={[["Lien", link.url]]} close={() => setLink(undefined)} />}
      <ErrorText error={error} />
      <Loaded from={people}>{(all) => <ul className="rows">{all.map((p) => (
        <li key={p.id} className={editing === p.id ? "editing" : undefined}><div><p className="strong">{p.name}{p.admin && <span className="tag">Administration</span>}{p.disabled && <span className="tag bad">Désactivé</span>}</p>
          <p className="muted">{[p.email, ...p.groups].join(", ")}</p><p className="muted">{p.pending ? "N'a pas encore ouvert son invitation" : p.second ? "Double vérification en place" : "Mot de passe seul"}{p.seenAt ? `. Connecté le ${day(p.seenAt)}` : ""}</p></div>
          <button aria-label={`Modifier ${p.name}`} aria-expanded={editing === p.id} onClick={() => setEditing(editing === p.id ? undefined : p.id)}>{editing === p.id ? "Fermer" : "Modifier"}</button>
          {editing === p.id && <div className="stack wide"><PersonForm person={p} self={p.id === me} groups={groups.data ?? []} submit={async (body) => { await call("PUT", `/admin/users/${p.id}`, body); setEditing(undefined); await reload(); }} />
            <div className="row"><button disabled={busy} onClick={() => act(async () => { setLink({ name: p.name, url: (await call<{ link: string }>("POST", `/admin/users/${p.id}/link`)).link }); scrollTo(0, 0); })}>Lien de nouveau mot de passe</button>
              {p.second && <button disabled={busy} onClick={() => { if (confirm(`Effacer les clés d'accès et l'application de codes de ${p.name} ? Ses sessions seront fermées.`)) act(() => call("DELETE", `/admin/users/${p.id}/factors`)); }}>Effacer sa double vérification</button>}
              {p.id !== me && <button disabled={busy} onClick={() => { if (confirm(`Supprimer définitivement le compte de ${p.name} ?`)) act(() => call("DELETE", `/admin/users/${p.id}`)); }}>Supprimer le compte</button>}</div></div>}</li>
      ))}</ul>}</Loaded>
      <Section title="Inviter une personne"><PersonForm key={link?.url} groups={groups.data ?? []} submit={async (body) => { const r = await call<{ link: string }>("POST", "/admin/users", body); setLink({ name: body.name, url: r.link }); scrollTo(0, 0); await reload(); }} /></Section>
      <Section title="Groupes"><Loaded from={groups}>{(all) => <ul className="rows">{all.map((g) => <li key={g.id}><p><span className="strong">{g.name}</span>, {plural(g.members, "personne")}</p><button disabled={busy} aria-label={`Supprimer le groupe ${g.name}`} onClick={() => { if (confirm(`Supprimer le groupe ${g.name} ?`)) act(() => call("DELETE", `/admin/groups/${g.id}`)); }}>Supprimer</button></li>)}</ul>}</Loaded>
        <form className="inline" onSubmit={(e) => { e.preventDefault(); const form = e.currentTarget; const name = new FormData(form).get("name"); act(async () => { await call("POST", "/admin/groups", { name }); form.reset(); }); }}><label>Nouveau groupe<input name="name" required maxLength={80} /></label><button disabled={busy}>Créer</button></form></Section>
    </>
  );
}

interface PersonBody { name: string; email: string; admin: boolean; disabled: boolean; groups: string[] }
function PersonForm({ person, self, groups, submit }: { person?: Person; self?: boolean; groups: Group[]; submit: (body: PersonBody) => Promise<void> }) {
  const { busy, error, run } = useAction();
  const [v, setV] = useState<PersonBody>({ name: person?.name ?? "", email: person?.email ?? "", admin: person?.admin ?? false, disabled: person?.disabled ?? false, groups: person?.groups ?? [] });
  return (
    <form className="stack" onSubmit={(e) => { e.preventDefault(); void run(() => submit(v)); }}>
      <label>Nom<input required maxLength={80} value={v.name} onChange={(e) => setV({ ...v, name: e.target.value })} autoComplete="off" /></label>
      <label>Adresse e-mail<input type="email" required maxLength={200} value={v.email} onChange={(e) => setV({ ...v, email: e.target.value })} autoComplete="off" /></label>
      {groups.length > 0 && <fieldset><legend>Groupes</legend><GroupChoice groups={groups} chosen={v.groups} change={(g) => setV({ ...v, groups: g })} /></fieldset>}
      {!self && <><label className="check"><input type="checkbox" checked={v.admin} onChange={(e) => setV({ ...v, admin: e.target.checked })} />Peut administrer Sésame</label>{person && <label className="check"><input type="checkbox" checked={v.disabled} onChange={(e) => setV({ ...v, disabled: e.target.checked })} />Compte désactivé : plus aucun accès, tout de suite</label>}</>}
      <ErrorText error={error} /><div><button className="primary" disabled={busy}>{person ? "Enregistrer" : "Créer l'invitation"}</button></div>
    </form>
  );
}

interface Client { id: string; name: string; secret: boolean; redirectUris: string[]; logoutUris: string[]; noticeUri: string | null; audience: string | null; service: boolean; device: boolean; trusted: boolean; strong: boolean; everyone: boolean; groups: string[] }
type ClientBody = Omit<Client, "id">;

export function ClientsPage() {
  const clients = useData<Client[]>("/admin/clients"), groups = useData<Group[]>("/admin/groups");
  const { busy, error, run } = useAction();
  const [editing, setEditing] = useState<string>();
  const [created, setCreated] = useState<{ id: string; secret: string | null }>();
  useTitle("Applications raccordées");
  const act = (action: () => Promise<unknown>) => void run(async () => { await action(); await clients.reload(); });
  return (
    <>
      <h1>Applications raccordées</h1>
      <p>Une application compatible OpenID Connect se règle avec cette adresse : <span className="code">{location.origin}</span></p>
      {created && <Once title={created.secret ? "Notez ce secret : il ne sera plus montré." : "Application créée."} values={[["Identifiant", created.id], ...(created.secret ? [["Secret", created.secret] as [string, string]] : [])]} close={() => setCreated(undefined)} />}
      <ErrorText error={error} />
      <Loaded from={clients}>{(all) => all.length === 0 ? <p>Aucune pour l'instant.</p> : <ul className="rows">{all.map((c) => (
        <li key={c.id} className={editing === c.id ? "editing" : undefined}><div><h2>{c.name}</h2><p className="muted"><span className="code">{c.id}</span></p><p>{c.everyone ? "Ouverte à tous" : c.groups.length ? `Réservée à ${c.groups.join(", ")}` : "Ouverte à personne"}{c.strong && ". Double vérification exigée"}{c.trusted && ". Entrée sans demander l'accord"}</p></div>
          <button aria-label={`Modifier ${c.name}`} aria-expanded={editing === c.id} onClick={() => setEditing(editing === c.id ? undefined : c.id)}>{editing === c.id ? "Fermer" : "Modifier"}</button>
          {editing === c.id && <div className="stack wide"><ClientForm client={c} groups={groups.data ?? []} submit={async (body) => { await call("PUT", `/admin/clients/${c.id}`, body); setEditing(undefined); await clients.reload(); }} />
            <div className="row">{c.secret && <button disabled={busy} onClick={() => { if (confirm(`Remplacer le secret de ${c.name} ? L'ancien cessera de marcher aussitôt.`)) act(async () => { setCreated(await call("POST", `/admin/clients/${c.id}/secret`)); scrollTo(0, 0); }); }}>Remplacer le secret</button>}<button disabled={busy} onClick={() => { if (confirm(`Supprimer ${c.name} ? Plus personne ne pourra y entrer.`)) act(() => call("DELETE", `/admin/clients/${c.id}`)); }}>Supprimer l'application</button></div></div>}</li>
      ))}</ul>}</Loaded>
      <Section title="Raccorder une application"><ClientForm key={created?.id} groups={groups.data ?? []} submit={async (body) => { setCreated(await call("POST", "/admin/clients", body)); scrollTo(0, 0); await clients.reload(); }} /></Section>
    </>
  );
}

const lines = (text: string) => text.split("\n").map((l) => l.trim()).filter(Boolean);
function ClientForm({ client, groups, submit }: { client?: Client; groups: Group[]; submit: (body: ClientBody) => Promise<void> }) {
  const { busy, error, run } = useAction();
  const [v, setV] = useState<ClientBody>(client ?? { name: "", secret: true, redirectUris: [], logoutUris: [], noticeUri: null, audience: null, service: false, device: false, trusted: false, strong: false, everyone: true, groups: [] });
  const [texts, setTexts] = useState({ redirect: v.redirectUris.join("\n"), logout: v.logoutUris.join("\n") });
  const box = (field: "service" | "device" | "trusted" | "strong", text: string) => <label className="check"><input type="checkbox" checked={v[field]} onChange={(e) => setV({ ...v, [field]: e.target.checked })} />{text}</label>;
  const save = (e: FormEvent) => { e.preventDefault(); const { id: _, ...body } = v as Client; void run(() => submit({ ...body, redirectUris: lines(texts.redirect), logoutUris: lines(texts.logout) })); };
  return (
    <form className="stack" onSubmit={save}>
      <label>Nom<input required maxLength={80} value={v.name} onChange={(e) => setV({ ...v, name: e.target.value })} autoComplete="off" /></label>
      {!client && <fieldset><legend>Où tourne-t-elle ?</legend>
        <label className="check"><input type="radio" name="sorte" checked={v.secret} onChange={() => setV({ ...v, secret: true })} />Sur un serveur, qui sait garder un secret</label>
        <label className="check"><input type="radio" name="sorte" checked={!v.secret} onChange={() => setV({ ...v, secret: false, service: false })} />Dans un navigateur, un téléphone ou un terminal</label></fieldset>}
      <label>Adresses de retour, une par ligne<textarea rows={2} value={texts.redirect} onChange={(e) => setTexts({ ...texts, redirect: e.target.value })} placeholder="https://journal.exemple.fr/retour" spellCheck={false} /></label>
      <fieldset><legend>Qui peut entrer ?</legend>
        <label className="check"><input type="radio" name="qui" checked={v.everyone} onChange={() => setV({ ...v, everyone: true })} />Tout le monde</label>
        <label className="check"><input type="radio" name="qui" checked={!v.everyone} onChange={() => setV({ ...v, everyone: false })} />Certains groupes</label>
        {!v.everyone && <div className="nested"><GroupChoice groups={groups} chosen={v.groups} change={(g) => setV({ ...v, groups: g })} /></div>}
        {box("strong", "Exiger la double vérification")}{box("trusted", "Ne pas demander l'accord de chacun : application de la maison")}</fieldset>
      <details open={!!client && (v.service || v.device || !!v.noticeUri || v.logoutUris.length > 0 || !!v.audience)}><summary>Réglages avancés</summary><div className="stack">
        <label>Adresses après déconnexion, une par ligne<textarea rows={2} value={texts.logout} onChange={(e) => setTexts({ ...texts, logout: e.target.value })} spellCheck={false} /></label>
        <label>Adresse à prévenir quand une session se ferme<input value={v.noticeUri ?? ""} onChange={(e) => setV({ ...v, noticeUri: e.target.value || null })} spellCheck={false} /></label>
        <label>API visée par ses jetons (« audience »)<input value={v.audience ?? ""} onChange={(e) => setV({ ...v, audience: e.target.value || null })} spellCheck={false} /></label>
        {v.secret && box("service", "Peut agir en son propre nom (client_credentials)")}{box("device", "Connexion par code sur un autre appareil")}</div></details>
      <ErrorText error={error} /><div><button className="primary" disabled={busy}>{client ? "Enregistrer" : "Raccorder"}</button></div>
    </form>
  );
}

export function JournalPage() {
  const first = useData<Event[]>("/admin/events");
  const [more, setMore] = useState<Event[]>([]);
  const [end, setEnd] = useState(false);
  const { busy, error, run } = useAction();
  const keys = useAction();
  useTitle("Journal");
  return (
    <>
      <h1>Journal</h1><p>Un an de connexions et de changements.</p>
      <Loaded from={first}>{(all) => { const events = [...all, ...more]; return <><EventList events={events} people />{!end && all.length === 100 && <div><button disabled={busy} onClick={() => void run(async () => { const next = await call<Event[]>("GET", `/admin/events?before=${events.at(-1)!.id}`); setMore([...more, ...next]); setEnd(next.length < 100); })}>Afficher la suite</button></div>}</>; }}</Loaded><ErrorText error={error} />
      <Section title="Clés de signature"><p>Elles se renouvellent toutes seules tous les trois mois. À remplacer à la main seulement si l'une d'elles a fuité : les jetons déjà signés cesseront d'être acceptés.</p><ErrorText error={keys.error} /><div><button disabled={keys.busy} onClick={() => { if (confirm("Remplacer les clés de signature maintenant ?")) void keys.run(async () => { await call("POST", "/admin/keys"); await first.reload(); setMore([]); }); }}>Remplacer les clés</button></div></Section>
    </>
  );
}
