import "@fontsource-variable/schibsted-grotesk";
import "./style.css";
import { type FormEvent, StrictMode, useEffect, useState } from "react";
import { createRoot } from "react-dom/client";
import { api, ApiError, type BoardSummary, messageOf, setSignedOutHandler, type User } from "./api";
import { BoardPage } from "./BoardPage";
import { ROLE_LABELS } from "./describe";
import { QuickAdd, useSubmit } from "./ui";

function Auth({ onSignedIn }: { onSignedIn: (user: User) => void }) {
  const [registering, setRegistering] = useState(false);
  const { busy, error, submit } = useSubmit();
  function send(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const form = new FormData(e.currentTarget);
    const text = (name: string) => String(form.get(name) ?? "");
    const login = { email: text("email"), password: text("password") };
    void submit(async () => onSignedIn(await (registering ? api.register({ ...login, name: text("name") }) : api.login(login))));
  }
  return (
    <main className="auth">
      <h1>Atelier</h1>
      <p>Des tableaux de tâches que toute l'équipe voit bouger en direct.</p>
      <form key={String(registering)} onSubmit={send}>
        <h2>{registering ? "Créer un compte" : "Se connecter"}</h2>
        {registering && <label>Nom<input name="name" required maxLength={80} autoComplete="name" /></label>}
        <label>Adresse e-mail<input name="email" type="email" required autoComplete="email" /></label>
        <label>Mot de passe
          <input name="password" type="password" required minLength={registering ? 10 : undefined} autoComplete={registering ? "new-password" : "current-password"} />
          {registering && <small>10 caractères minimum</small>}
        </label>
        {error && <p role="alert" className="error">{error}</p>}
        <button className="primary" disabled={busy}>{registering ? "Créer mon compte" : "Me connecter"}</button>
        <button type="button" className="quiet" onClick={() => setRegistering(!registering)}>{registering ? "J'ai déjà un compte" : "Créer un compte"}</button>
      </form>
    </main>
  );
}

function Boards() {
  const [boards, setBoards] = useState<BoardSummary[]>();
  const [error, setError] = useState("");
  useEffect(() => {
    api.boards().then(setBoards, (e) => setError(messageOf(e)));
  }, []);
  return (
    <main className="page">
      <h1>Mes tableaux</h1>
      {error && <p role="alert" className="error">{error}</p>}
      {boards?.length === 0 && <p className="hint">Créez votre premier tableau pour commencer.</p>}
      <ul className="boards">
        {boards?.map((b) => (
          <li key={b.id}><a href={`#/tableaux/${b.id}`}><strong>{b.name}</strong><span>{b.cards} carte{b.cards > 1 ? "s" : ""}, {ROLE_LABELS[b.role].toLowerCase()}</span></a></li>
        ))}
      </ul>
      <QuickAdd label="Nom du nouveau tableau" action="Créer" maxLength={80} onAdd={async (name) => { location.hash = `#/tableaux/${(await api.createBoard(name)).id}`; }} />
    </main>
  );
}

function App() {
  const [user, setUser] = useState<User | null>();
  const [failure, setFailure] = useState("");
  const [hash, setHash] = useState(location.hash);
  useEffect(() => {
    setSignedOutHandler(() => setUser(null));
    api.me().then(setUser, (e) => {
      if (!(e instanceof ApiError && e.status === 401)) setFailure(messageOf(e));
    });
    const update = () => setHash(location.hash);
    addEventListener("hashchange", update);
    return () => removeEventListener("hashchange", update);
  }, []);

  if (failure) return <main className="page"><p role="alert" className="error">{failure}</p><button onClick={() => location.reload()}>Réessayer</button></main>;
  if (user === undefined) return null;
  if (!user) return <Auth onSignedIn={setUser} />;
  const boardId = Number(/^#\/tableaux\/(\d+)$/.exec(hash)?.[1]);
  return (
    <>
      <header className="top">
        <a className="brand" href="#/">Atelier</a>
        <span className="who">{user.name}</span>
        <button onClick={() => api.logout().then(() => setUser(null), (e) => setFailure(messageOf(e)))}>Se déconnecter</button>
      </header>
      {boardId ? <BoardPage key={boardId} id={boardId} user={user} /> : <Boards />}
    </>
  );
}

createRoot(document.getElementById("root")!).render(<StrictMode><App /></StrictMode>);
