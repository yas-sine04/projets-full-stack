import "@fontsource-variable/onest";
import "./style.css";
import { type FormEvent, useCallback, useEffect, useState } from "react";
import { createRoot } from "react-dom/client";
import { Admin } from "./Admin";
import { call, ErrorText, go, setSignedOutHandler, useAction, useEvents, useLocation, useTitle } from "./lib";
import { Mail } from "./Mail";
import type { Me } from "./mail";
import { SettingsPage } from "./Settings";

function App() {
  const [me, setMe] = useState<Me | null>();
  const [error, setError] = useState<unknown>();
  const load = useCallback(() => {
    setError(undefined);
    call<{ signedIn: boolean } & Me>("GET", "/session").then((s) => setMe(s.signedIn ? s : null), setError);
  }, []);
  useEffect(() => { setSignedOutHandler(() => setMe(null)); load(); }, [load]);
  if (error) return <main className="alone"><ErrorText error={error} /><button className="primary" onClick={load}>Réessayer</button></main>;
  if (me === undefined) return <main className="alone"><p role="status" className="muted">Ouverture de l'enveloppe…</p></main>;
  return me ? <Inside me={me} reload={load} /> : <SignIn done={load} />;
}

function Inside({ me, reload }: { me: Me; reload: () => void }) {
  useEvents();
  const page = useLocation().pathname.split("/")[1];
  const signOut = async () => { await call("DELETE", "/session").catch(() => {}); go("/", true); reload(); };
  if (page === "reglages") return <SettingsPage me={me} renamed={reload} signOut={signOut} />;
  if (page === "administration" && me.admin) return <Admin me={me} signOut={signOut} />;
  return <Mail me={me} signOut={signOut} />;
}

function SignIn({ done }: { done: () => void }) {
  useTitle("Connexion");
  const { busy, error, run } = useAction();
  const submit = (e: FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    const f = new FormData(e.currentTarget);
    void run(async () => { await call("POST", "/session", { email: f.get("email"), password: f.get("password") }); done(); });
  };
  return (
    <main className="signin">
      <form onSubmit={submit} className="letter">
        <h1 className="brand">Pli</h1>
        <p className="muted">Votre courrier, chez vous.</p>
        <label>Adresse<input name="email" type="email" required autoComplete="username" autoFocus /></label>
        <label>Mot de passe<input name="password" type="password" required autoComplete="current-password" /></label>
        <ErrorText error={error} />
        <button className="primary" disabled={busy}>{busy ? "Connexion…" : "Se connecter"}</button>
      </form>
    </main>
  );
}

createRoot(document.getElementById("root")!).render(<App />);
