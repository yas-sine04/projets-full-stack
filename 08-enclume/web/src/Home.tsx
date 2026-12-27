import { type FormEvent, useState } from "react";
import { Ago, call, ErrorText, go, Loaded, query, Secret, useAction, useData, useLocation, useTitle } from "./lib";
import { type Account, type Notice, type Repo, type RepoSummary, urlOf } from "./types";

export function Home() {
  const search = useLocation().searchParams.get("q") ?? "";
  const repos = useData<RepoSummary[]>(`/repos${query({ q: search })}`);
  useTitle("Dépôts");
  return (
    <main className="page">
      <div className="title-row"><h1>{search ? "Dépôts trouvés" : "Mes dépôts"}</h1><a className="button primary" href="/nouveau">Nouveau dépôt</a></div>
      <form role="search" className="row" onSubmit={(e) => { e.preventDefault(); go(`/${query({ q: String(new FormData(e.currentTarget).get("q")) })}`); }}>
        <input name="q" type="search" key={search} defaultValue={search} aria-label="Chercher un dépôt" placeholder="Les vôtres et les publics" /><button>Chercher</button>
      </form>
      <Loaded from={repos}>{(list) => list.length === 0 ? <p className="muted">{search ? "Aucun dépôt ne correspond." : "Vous n'avez pas encore de dépôt."}</p> : (
        <ul className="list">{list.map((r) => (
          <li key={urlOf(r)}>
            <div><a className="strong" href={urlOf(r)}>{r.owner}/{r.name}</a>{r.isPrivate && <span className="tag">Privé</span>}<p className="muted">{r.description}</p></div>
            <span className="muted">Modifié <Ago date={r.updatedAt} /></span>
          </li>
        ))}</ul>
      )}</Loaded>
    </main>
  );
}

export function NewRepo() {
  const { busy, error, run } = useAction();
  useTitle("Nouveau dépôt");
  function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const form = new FormData(e.currentTarget);
    void run(async () => go(urlOf(await call<Repo>("POST", "/repos", { name: form.get("name"), description: form.get("description"), isPrivate: form.get("visibility") === "private" }))));
  }
  return (
    <main className="page narrow">
      <h1>Nouveau dépôt</h1>
      <form className="stack" onSubmit={submit}>
        <label>Nom<input name="name" required maxLength={60} autoComplete="off" /></label>
        <label>Description <input name="description" maxLength={300} placeholder="Facultatif" /></label>
        <fieldset><legend>Qui peut le lire ?</legend>
          <label className="choice"><input type="radio" name="visibility" value="private" defaultChecked />Privé : vous et les membres que vous ajoutez</label>
          <label className="choice"><input type="radio" name="visibility" value="public" />Public : tout le monde, même sans compte</label>
        </fieldset>
        <ErrorText error={error} />
        <div><button className="primary" disabled={busy}>Créer le dépôt</button></div>
      </form>
    </main>
  );
}

export function Notifications({ onRead }: { onRead: () => void }) {
  const notices = useData<Notice[]>("/notifications");
  const { busy, error, run } = useAction();
  useTitle("Notifications");
  return (
    <main className="page">
      <div className="title-row"><h1>Notifications</h1>{notices.data?.some((n) => n.unread) && <button disabled={busy} onClick={() => void run(async () => { await call("POST", "/notifications/read"); await notices.reload(); onRead(); })}>Tout marquer comme lu</button>}</div>
      <ErrorText error={error} />
      <Loaded from={notices}>{(list) => list.length === 0 ? <p className="muted">Rien pour l'instant. Vous serez prévenu ici quand on vous cite ou qu'on répond à vos discussions.</p> : (
        <ul className="list">{list.map((n) => (
          <li key={`${n.owner}/${n.repo}/${n.number}`} className={n.unread ? "unread" : ""}>
            <div><a className="strong" href={`/${n.owner}/${n.repo}/${n.pull ? "fusions" : "tickets"}/${n.number}`}>{n.title}</a><p className="muted">{n.owner}/{n.repo} #{n.number} · {n.summary}</p></div>
            <span className="muted"><Ago date={n.updatedAt} /></span>
          </li>
        ))}</ul>
      )}</Loaded>
    </main>
  );
}

interface Token { id: number; name: string; canWrite: boolean; createdAt: string; usedAt: string | null }

export function AccountPage({ account }: { account: Account }) {
  const tokens = useData<Token[]>("/tokens");
  const [created, setCreated] = useState("");
  const { busy, error, run } = useAction();
  useTitle("Mon compte");
  function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const element = e.currentTarget;
    const form = new FormData(element);
    void run(async () => {
      setCreated((await call<{ token: string }>("POST", "/tokens", { name: form.get("name"), canWrite: form.get("access") === "write" })).token);
      element.reset();
      await tokens.reload();
    });
  }
  return (
    <main className="page">
      <h1>Mon compte</h1>
      <p>Connecté en tant que <strong>{account.name}</strong> ({account.username}).</p>
      <h2>Jetons d'accès</h2>
      <p className="muted">Git les demande comme mot de passe pour cloner ou envoyer. L'API les accepte dans l'en-tête « Authorization: Bearer ».</p>
      <form className="row" onSubmit={submit}>
        <label>Nom du jeton<input name="name" required maxLength={60} placeholder="Ordinateur portable" /></label>
        <label>Permet de<select name="access"><option value="write">lire et écrire</option><option value="read">lire seulement</option></select></label>
        <button className="primary" disabled={busy}>Créer un jeton</button>
      </form>
      <ErrorText error={error} />
      {created && <Secret value={created}>Copiez ce jeton maintenant : il ne sera plus affiché.</Secret>}
      <Loaded from={tokens}>{(list) => (
        <ul className="list">{list.map((t) => (
          <li key={t.id}>
            <div><span className="strong">{t.name}</span><p className="muted">{t.canWrite ? "Lecture et écriture" : "Lecture seule"} · {t.usedAt ? <>utilisé <Ago date={t.usedAt} /></> : "jamais utilisé"}</p></div>
            <button disabled={busy} aria-label={`Supprimer ${t.name}`} onClick={() => { if (confirm(`Supprimer « ${t.name} » ? Ce qui l'utilise perdra l'accès.`)) void run(async () => { await call("DELETE", `/tokens/${t.id}`); await tokens.reload(); }); }}>Supprimer</button>
          </li>
        ))}</ul>
      )}</Loaded>
    </main>
  );
}
