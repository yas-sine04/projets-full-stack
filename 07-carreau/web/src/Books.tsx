import { type FormEvent, useCallback, useEffect, useState } from "react";
import { type Account, api, type Summary } from "./api";
import { ErrorText, useAction } from "./ui";

const DATE = new Intl.DateTimeFormat("fr-FR", { dateStyle: "medium", timeStyle: "short" });

export function Books({ account }: { account: Account }) {
  const [books, setBooks] = useState<Summary[]>();
  const { busy, error, run } = useAction();
  const load = useCallback(async () => setBooks(await api.books()), []);
  useEffect(() => {
    document.title = "Mes classeurs | Carreau";
    void run(load);
  }, [run, load]);
  function create(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const title = String(new FormData(e.currentTarget).get("title"));
    void run(async () => { location.hash = `#/classeurs/${(await api.create(title)).id}`; });
  }
  function remove(b: Summary) {
    if (b.role === "OWNER") {
      if (confirm(`Supprimer « ${b.title} » pour tout le monde ? C'est définitif.`)) void run(async () => { await api.remove(b.id); await load(); });
    } else if (confirm(`Quitter « ${b.title} » ? Il faudra un nouveau lien pour y revenir.`)) void run(async () => { await api.removeMember(b.id, account.id); await load(); });
  }
  return (
    <main className="page">
      <h1>Mes classeurs</h1>
      <form className="inline" onSubmit={create}>
        <label>Titre<input name="title" required maxLength={100} placeholder="Budget de l'été" /></label>
        <button className="primary" disabled={busy}>Créer un classeur</button>
      </form>
      <ErrorText error={error} />
      {books?.length === 0 && <p className="hint">Aucun classeur pour l'instant. Créez-en un, ou ouvrez un lien qu'on vous a transmis.</p>}
      <ul className="books">
        {books?.map((b) => (
          <li key={b.id}>
            <a href={`#/classeurs/${b.id}`}>{b.title}</a>
            <span>{b.role === "OWNER" ? "À vous" : b.role === "EDITOR" ? "Partagé, modifiable" : "Partagé, en lecture"}</span>
            <time dateTime={b.updatedAt}>{DATE.format(new Date(b.updatedAt))}</time>
            <button disabled={busy} aria-label={`${b.role === "OWNER" ? "Supprimer" : "Quitter"} ${b.title}`} onClick={() => remove(b)}>{b.role === "OWNER" ? "Supprimer" : "Quitter"}</button>
          </li>
        ))}
      </ul>
    </main>
  );
}
