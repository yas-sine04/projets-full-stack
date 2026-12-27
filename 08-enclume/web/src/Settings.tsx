import { type FormEvent, type ReactNode, useState } from "react";
import { Ago, call, ErrorText, go, Loaded, plural, query, Secret, useAction, useData, useTitle } from "./lib";
import { LabelChip } from "./Tickets";
import { apiOf, type Branches, type Label, type Member, type RepoProps, type Role } from "./types";

const ROLES: Record<Role, string> = { READ: "Lecture", WRITE: "Écriture", ADMIN: "Administration" };
const TONES = ["Gris", "Rouge", "Orange", "Jaune", "Vert", "Bleu", "Violet"];

/** Formulaire d'une section : envoie les champs, puis relit. */
function useForm(reload: () => Promise<unknown> | void) {
  const { busy, error, run } = useAction();
  const submit = (action: (form: FormData) => Promise<unknown>) => (e: FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    const element = e.currentTarget;
    const form = new FormData(element);
    void run(async () => { await action(form); element.reset(); await reload(); });
  };
  const act = (action: () => Promise<unknown>) => void run(async () => { await action(); await reload(); });
  return { busy, error, submit, act };
}

const Section = ({ title, hint, children }: { title: string; hint?: string; children: ReactNode }) => <section className="stack"><h2>{title}</h2>{hint && <p className="muted">{hint}</p>}{children}</section>;

export function SettingsPage(props: RepoProps) {
  useTitle(`Réglages · ${props.repo.name}`);
  return <div className="stack settings"><General {...props} /><Members {...props} /><Protections {...props} /><Labels {...props} /><Runners {...props} />{props.repo.ownerId === props.account?.id && <Danger {...props} />}</div>;
}

function General({ repo, reloadRepo }: RepoProps) {
  const branches = useData<Branches>(`${apiOf(repo)}/branches`);
  const { busy, error, run } = useAction();
  const [saved, setSaved] = useState(false);
  return (
    <Section title="Général">
      <form className="stack" onChange={() => setSaved(false)} onSubmit={(e) => { e.preventDefault(); const form = new FormData(e.currentTarget); void run(async () => { await call("PATCH", apiOf(repo), { description: form.get("description"), isPrivate: form.get("visibility") === "private", defaultBranch: form.get("branch") }); setSaved(true); reloadRepo(); }); }}>
        <label>Description<input name="description" defaultValue={repo.description} maxLength={300} /></label>
        <div className="row">
          <label>Lecture<select name="visibility" defaultValue={repo.isPrivate ? "private" : "public"}><option value="private">Membres seulement</option><option value="public">Tout le monde</option></select></label>
          {branches.data && branches.data.branches.length > 0 && <label>Branche par défaut<select name="branch" defaultValue={repo.defaultBranch}>{branches.data.branches.map((b) => <option key={b.name}>{b.name}</option>)}</select></label>}
        </div>
        <ErrorText error={error} />
        <div className="row"><button className="primary" disabled={busy}>Enregistrer</button>{saved && <span role="status">Enregistré</span>}</div>
      </form>
    </Section>
  );
}

function Members({ repo }: RepoProps) {
  const members = useData<Member[]>(`${apiOf(repo)}/members`);
  const { busy, error, submit, act } = useForm(members.reload);
  return (
    <Section title="Membres" hint="Lecture : consulter et commenter. Écriture : envoyer, relire et fusionner. Administration : tous les réglages.">
      <Loaded from={members}>{(list) => <ul className="list box">{list.map((m) => (
        <li key={m.id}><div><span className="strong">{m.name}</span> <span className="muted">{m.username}</span></div>
          {m.owner ? <span className="muted">Propriétaire</span> : <div className="row">
            <select aria-label={`Rôle de ${m.username}`} value={m.role} disabled={busy} onChange={(e) => act(() => call("PUT", `${apiOf(repo)}/members`, { username: m.username, role: e.target.value }))}>{Object.entries(ROLES).map(([k, v]) => <option key={k} value={k}>{v}</option>)}</select>
            <button disabled={busy} aria-label={`Retirer ${m.username}`} onClick={() => act(() => call("DELETE", `${apiOf(repo)}/members/${m.id}`))}>Retirer</button>
          </div>}
        </li>
      ))}</ul>}</Loaded>
      <form className="row" onSubmit={submit((f) => call("PUT", `${apiOf(repo)}/members`, { username: f.get("username"), role: f.get("role") }))}>
        <label>Identifiant<input name="username" required maxLength={39} autoComplete="off" /></label>
        <label>Rôle<select name="role" defaultValue="WRITE">{Object.entries(ROLES).map(([k, v]) => <option key={k} value={k}>{v}</option>)}</select></label>
        <button className="primary" disabled={busy}>Ajouter</button>
      </form>
      <ErrorText error={error} />
    </Section>
  );
}

function Protections({ repo }: RepoProps) {
  const rules = useData<{ branch: string; approvals: number; requireCi: boolean }[]>(`${apiOf(repo)}/protections`);
  const { busy, error, submit, act } = useForm(rules.reload);
  return (
    <Section title="Branches protégées" hint="On n'y envoie rien directement : tout passe par une demande de fusion.">
      <Loaded from={rules}>{(list) => list.length === 0 ? <p className="muted">Aucune.</p> : <ul className="list box">{list.map((r) => (
        <li key={r.branch}><div><code className="strong">{r.branch}</code><p className="muted">{r.approvals === 0 ? "Sans approbation" : `${plural(r.approvals, "approbation")} sur le dernier commit`}{r.requireCi && ", pipeline réussi"}</p></div><button disabled={busy} aria-label={`Ne plus protéger ${r.branch}`} onClick={() => act(() => call("DELETE", `${apiOf(repo)}/protections${query({ branch: r.branch })}`))}>Ne plus protéger</button></li>
      ))}</ul>}</Loaded>
      <form className="row" onSubmit={submit((f) => call("PUT", `${apiOf(repo)}/protections`, { branch: String(f.get("branch")).trim(), approvals: Number(f.get("approvals")), requireCi: f.has("ci") }))}>
        <label>Branche<input name="branch" required maxLength={200} defaultValue={repo.defaultBranch} autoComplete="off" /></label>
        <label>Approbations<input name="approvals" type="number" min={0} max={10} defaultValue={1} required /></label>
        <label className="choice"><input type="checkbox" name="ci" />Exiger un pipeline réussi</label>
        <button className="primary" disabled={busy}>Protéger</button>
      </form>
      <ErrorText error={error} />
    </Section>
  );
}

function Labels({ repo }: RepoProps) {
  const labels = useData<Label[]>(`${apiOf(repo)}/labels`);
  const { busy, error, submit, act } = useForm(labels.reload);
  return (
    <Section title="Étiquettes">
      <Loaded from={labels}>{(list) => list.length === 0 ? <p className="muted">Aucune.</p> : <ul className="list box">{list.map((l) => <li key={l.id}><LabelChip label={l} /><button disabled={busy} aria-label={`Supprimer l'étiquette ${l.name}`} onClick={() => act(() => call("DELETE", `${apiOf(repo)}/labels/${l.id}`))}>Supprimer</button></li>)}</ul>}</Loaded>
      <form className="row" onSubmit={submit((f) => call("POST", `${apiOf(repo)}/labels`, { name: f.get("name"), tone: Number(f.get("tone")) }))}>
        <label>Nom<input name="name" required maxLength={40} autoComplete="off" /></label>
        <label>Couleur<select name="tone">{TONES.map((t, i) => <option key={t} value={i}>{t}</option>)}</select></label>
        <button className="primary" disabled={busy}>Ajouter</button>
      </form>
      <ErrorText error={error} />
    </Section>
  );
}

function Runners({ repo }: RepoProps) {
  const runners = useData<{ id: number; name: string; shared: boolean; seenAt: string | null }[]>(`${apiOf(repo)}/runners`);
  const { busy, error, submit, act } = useForm(runners.reload);
  const [token, setToken] = useState("");
  return (
    <Section title="Exécuteurs" hint="Les programmes qui font tourner les pipelines. Un exécuteur ajouté ici ne sert qu'à ce dépôt.">
      <Loaded from={runners}>{(list) => list.length === 0 ? <p className="muted">Aucun : les pipelines resteront en attente.</p> : <ul className="list box">{list.map((r) => (
        <li key={r.id}><div><span className="strong">{r.name}</span><p className="muted">{r.shared && "Commun à tous les dépôts, "}{r.seenAt ? <>vu <Ago date={r.seenAt} /></> : "jamais connecté"}</p></div>{!r.shared && <button disabled={busy} aria-label={`Supprimer l'exécuteur ${r.name}`} onClick={() => act(() => call("DELETE", `${apiOf(repo)}/runners/${r.id}`))}>Supprimer</button>}</li>
      ))}</ul>}</Loaded>
      <form className="row" onSubmit={submit(async (f) => setToken((await call<{ token: string }>("POST", `${apiOf(repo)}/runners`, { name: f.get("name") })).token))}>
        <label>Nom<input name="name" required maxLength={60} autoComplete="off" /></label><button className="primary" disabled={busy}>Ajouter un exécuteur</button>
      </form>
      <ErrorText error={error} />
      {token && <Secret value={token}>Donnez ce jeton à l'exécuteur dans RUNNER_TOKEN. Il ne sera plus affiché.</Secret>}
    </Section>
  );
}

function Danger({ repo }: RepoProps) {
  const { busy, error, run } = useAction();
  const name = `${repo.owner}/${repo.name}`;
  return (
    <Section title="Supprimer le dépôt" hint="Le code, les tickets et les pipelines seront effacés. C'est définitif.">
      <form className="row" onSubmit={(e) => { e.preventDefault(); if (new FormData(e.currentTarget).get("name") === name) void run(async () => { await call("DELETE", apiOf(repo)); go("/"); }); }}>
        <label>Pour confirmer, écrivez {name}<input name="name" required pattern={name.replace(/[.\-/]/g, "\\$&")} autoComplete="off" /></label><button className="danger" disabled={busy}>Supprimer définitivement</button>
      </form>
      <ErrorText error={error} />
    </Section>
  );
}
