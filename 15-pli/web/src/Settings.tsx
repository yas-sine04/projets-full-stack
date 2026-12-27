import { type FormEvent, type ReactNode, useState } from "react";
import { call, ErrorText, Loaded, refresh, useAction, useData, useLocation, useTitle } from "./lib";
import type { Folder, Me, Settings } from "./mail";
import { Side, sorted } from "./Mail";
import { Dialog, Icon } from "./ui";

const TABS = [["", "Moi"], ["absence", "Absence"], ["regles", "Règles"], ["dossiers", "Dossiers"], ["logiciels", "Logiciels"], ["mot-de-passe", "Mot de passe"]] as const;

export function Shell({ me, signOut, page, title, tabs, children }: { me: Me; signOut: () => void; page: string; title: string; tabs: readonly (readonly [string, string])[]; children: ReactNode }) {
  const folders = useData<Folder[]>("/folders"), tab = useLocation().pathname.split("/")[2] ?? "", [open, setOpen] = useState(false);
  useTitle(title);
  return (
    <div className={`mail pages${open ? " menu" : ""}`}>
      <Side me={me} folders={folders} signOut={signOut} page={page} close={() => setOpen(false)} />
      <main className="page">
        <div className="page-head"><button className="quiet only-small" onClick={() => setOpen(true)} aria-label="Dossiers" aria-expanded={open}><Icon name="menu" /></button><h1>{title}</h1></div>
        <nav className="tabs" aria-label={title}>{tabs.map(([path, name]) => <a key={path} href={`/${page}${path && `/${path}`}`} aria-current={path === tab ? "page" : undefined}>{name}</a>)}</nav>
        {children}
      </main>
    </div>
  );
}

export function SettingsPage({ me, renamed, signOut }: { me: Me; renamed: () => void; signOut: () => void }) {
  const tab = useLocation().pathname.split("/")[2] ?? "", settings = useData<Settings>("/settings");
  return (
    <Shell me={me} signOut={signOut} page="reglages" title="Réglages" tabs={TABS}>
      {tab === "regles" ? <Rules /> : tab === "dossiers" ? <Folders /> : tab === "mot-de-passe" ? <Password /> : <Loaded from={settings}>{(s) => tab === "absence" ? <Away s={s} /> : tab === "logiciels" ? <Apps s={s} me={me} /> : <Self s={s} renamed={renamed} />}</Loaded>}
    </Shell>
  );
}

/** Un formulaire qui dit quand c'est fait. */
export function Form({ submit, action = "Enregistrer", done = "Enregistré.", children }: { submit: (f: FormData, form: HTMLFormElement) => Promise<unknown>; action?: string; done?: string; children: ReactNode }) {
  const { busy, error, run } = useAction(), [ok, setOk] = useState(false);
  const send = async (e: FormEvent<HTMLFormElement>) => { e.preventDefault(); const form = e.currentTarget; setOk(false); if (await run(() => submit(new FormData(form), form))) setOk(true); };
  return <form onSubmit={send} onChange={() => setOk(false)}>{children}<ErrorText error={error} /><p className="row"><button className="primary" disabled={busy}>{action}</button><span role="status" className="muted">{ok && done}</span></p></form>;
}
const save = (s: Settings, more: Partial<Settings>) => call("PUT", "/settings", { ...s, ...more }).then(refresh);

function Self({ s, renamed }: { s: Settings; renamed: () => void }) {
  return (
    <Form submit={async (f) => { await save(s, { name: String(f.get("name")), signature: String(f.get("signature")) }); renamed(); }}>
      <label>Nom affiché<input name="name" defaultValue={s.name} required maxLength={100} autoComplete="name" /></label>
      <label>Signature<textarea name="signature" rows={4} defaultValue={s.signature} maxLength={2000} /></label>
      <p className="muted">Vos adresses : {s.addresses.join(", ")}. On vous joint aussi avec un mot de plus, comme {s.addresses[0]!.replace("@", "+achats@")}.</p>
    </Form>
  );
}

const day = (at: number | null) => { if (!at) return ""; const d = new Date(at); return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`; };
function Away({ s }: { s: Settings }) {
  const active = !!s.awayUntil && s.awayUntil > Date.now(), [on, setOn] = useState(active);
  return (
    <Form submit={(f) => save(s, on ? { awayUntil: new Date(`${f.get("until")}T23:59:59`).getTime(), awaySubject: String(f.get("subject")), awayText: String(f.get("text")) } : { awayUntil: null })}>
      <p className="muted">Pendant votre absence, chaque personne qui vous écrit reçoit cette réponse, une fois tous les quatre jours. Les listes et les robots n'en reçoivent pas.</p>
      <label className="switch"><input type="checkbox" checked={on} onChange={(e) => setOn(e.target.checked)} />Répondre à ma place</label>
      {on && <><label>Dernier jour d'absence<input type="date" name="until" required defaultValue={active ? day(s.awayUntil) : ""} min={day(Date.now())} /></label><label>Objet<input name="subject" defaultValue={s.awaySubject} maxLength={200} placeholder="Absence : (objet du message reçu)" /></label><label>Réponse<textarea name="text" rows={5} required defaultValue={s.awayText} maxLength={5000} /></label></>}
    </Form>
  );
}

type Rule = { id: number; field: "from" | "to" | "subject"; contains: string; folder: number | null; read: boolean; star: boolean };
const FIELDS = { from: "l'expéditeur", to: "un destinataire", subject: "l'objet" };
function Rules() {
  const rules = useData<Rule[]>("/rules"), folders = useData<Folder[]>("/folders"), { error, run } = useAction();
  return (
    <>
      <p className="muted">Les règles s'appliquent au courrier qui arrive. Si plusieurs rangent le même message, la première l'emporte.</p>
      <Loaded from={rules}>{(l) => l.length ? <ul className="rows">{l.map((r) => <li key={r.id}><span>Si {FIELDS[r.field]} contient <b>{r.contains}</b> : {[r.folder && `ranger dans « ${folders.data?.find((f) => f.id === r.folder)?.name.replace(/^INBOX$/, "Réception") ?? "…"} »`, r.read && "marquer lu", r.star && "suivre"].filter(Boolean).join(", ")}</span><button onClick={() => run(() => call("DELETE", `/rules/${r.id}`).then(refresh))} aria-label={`Supprimer la règle « ${r.contains} »`}>Supprimer</button></li>)}</ul> : <p>Aucune règle.</p>}</Loaded>
      <ErrorText error={error} />
      <h2>Nouvelle règle</h2>
      <Form action="Ajouter" done="Ajoutée." submit={async (f, form) => { await call("POST", "/rules", { field: f.get("field"), contains: f.get("words"), folder: f.get("folder") ? Number(f.get("folder")) : null, read: f.has("read"), star: f.has("star") }); form.reset(); refresh(); }}>
        <div className="pair"><label>Si<select name="field">{Object.entries(FIELDS).map(([k, v]) => <option key={k} value={k}>{v}</option>)}</select></label><label>contient<input name="words" required maxLength={200} /></label></div>
        <label>Ranger dans<select name="folder" defaultValue=""><option value="">(ne pas déplacer)</option>{sorted(folders.data ?? []).filter((f) => !["drafts", "sent", "inbox"].includes(f.role ?? "")).map((f) => <option key={f.id} value={f.id}>{f.name}</option>)}</select></label>
        <p className="row"><label className="switch"><input type="checkbox" name="read" />Marquer lu</label><label className="switch"><input type="checkbox" name="star" />Suivre</label></p>
      </Form>
    </>
  );
}

function Folders() {
  const folders = useData<Folder[]>("/folders"), [renaming, setRenaming] = useState<Folder | null>(null), [deleting, setDeleting] = useState<Folder | null>(null), { error, run } = useAction();
  return (
    <>
      <Loaded from={folders}>{(l) => { const own = sorted(l).filter((f) => !f.role); return own.length ? <ul className="rows">{own.map((f) => <li key={f.id}><span>{f.name}</span><button onClick={() => setRenaming(f)} aria-label={`Renommer ${f.name}`}>Renommer</button><button onClick={() => setDeleting(f)} aria-label={`Supprimer ${f.name}`}>Supprimer</button></li>)}</ul> : <p>Vous n'avez pas encore de dossier.</p>; }}</Loaded>
      <h2>Nouveau dossier</h2>
      <Form action="Créer" done="Créé." submit={async (f, form) => { await call("POST", "/folders", { name: f.get("name") }); form.reset(); refresh(); }}><label>Nom<input name="name" required maxLength={200} /></label><p className="muted">Une barre oblique range un dossier dans un autre : Clients/Dupont.</p></Form>
      {renaming && <Dialog title={`Renommer « ${renaming.name} »`} close={() => setRenaming(null)}><Form action="Renommer" submit={async (f) => { await call("PUT", `/folders/${renaming.id}`, { name: f.get("name") }); refresh(); setRenaming(null); }}><label>Nouveau nom<input name="name" required defaultValue={renaming.name} autoFocus maxLength={200} /></label></Form></Dialog>}
      {deleting && <Dialog title={`Supprimer « ${deleting.name} » ?`} close={() => setDeleting(null)}><p>{deleting.total ? `Ses messages (${deleting.total}) seront supprimés avec lui, sans passer par la corbeille.` : "Ce dossier est vide."}</p><ErrorText error={error} /><p className="row"><button className="danger" onClick={() => run(async () => { await call("DELETE", `/folders/${deleting.id}`); refresh(); setDeleting(null); })}>Supprimer</button><button onClick={() => setDeleting(null)}>Annuler</button></p></Dialog>}
    </>
  );
}

function Apps({ s, me }: { s: Settings; me: Me }) {
  const list = useData<{ id: number; name: string; created: number; used: number | null }[]>("/app-passwords"), [fresh, setFresh] = useState<string | null>(null), { error, run } = useAction();
  return (
    <>
      <p className="muted">Pour lire votre courrier dans Thunderbird, sur un téléphone ou ailleurs. Donnez à chaque logiciel son propre mot de passe : vous pourrez le retirer sans toucher aux autres.</p>
      <dl className="details wide"><dt>Identifiant</dt><dd>{me.email}</dd><dt>Réception (IMAP)</dt><dd>{s.host}, port {s.ports.imaps} (TLS) ou {s.ports.imap} (STARTTLS)</dd><dt>Envoi (SMTP)</dt><dd>{s.host}, port {s.ports.submissions} (TLS) ou {s.ports.submission} (STARTTLS)</dd></dl>
      <Loaded from={list}>{(l) => l.length ? <ul className="rows">{l.map((p) => <li key={p.id}><span><b>{p.name}</b><small>{p.used ? `Utilisé le ${new Date(p.used).toLocaleDateString("fr-FR")}` : "Jamais utilisé"}</small></span><button onClick={() => run(() => call("DELETE", `/app-passwords/${p.id}`).then(list.reload))} aria-label={`Retirer ${p.name}`}>Retirer</button></li>)}</ul> : <p>Aucun logiciel.</p>}</Loaded>
      <ErrorText error={error} />
      {fresh && <div className="secret" role="status"><p>Mot de passe à recopier maintenant, il ne sera plus affiché :</p><code>{fresh}</code></div>}
      <h2>Ajouter un logiciel</h2>
      <Form action="Créer un mot de passe" done="Créé." submit={async (f, form) => { setFresh((await call<{ password: string }>("POST", "/app-passwords", { name: f.get("name") })).password); form.reset(); await list.reload(); }}><label>Nom<input name="name" required maxLength={80} placeholder="Téléphone" /></label></Form>
    </>
  );
}

function Password() {
  return (
    <Form done="Mot de passe changé. Les autres sessions sont fermées." submit={async (f, form) => { if (f.get("password") !== f.get("again")) throw new Error("Les deux mots de passe sont différents."); await call("PUT", "/settings/password", { current: f.get("current"), password: f.get("password") }); form.reset(); }}>
      <label>Mot de passe actuel<input type="password" name="current" required autoComplete="current-password" /></label>
      <label>Nouveau mot de passe<input type="password" name="password" required minLength={10} autoComplete="new-password" /></label>
      <label>Encore une fois<input type="password" name="again" required autoComplete="new-password" /></label>
    </Form>
  );
}
