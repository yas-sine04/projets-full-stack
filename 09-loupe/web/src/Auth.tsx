import { type FormEvent, useState } from "react";
import { call, ErrorText, useAction, useTitle } from "./lib";
import type { Account } from "./types";

export function Auth({ onSignedIn }: { onSignedIn: (a: Account) => void }) {
  const [register, setRegister] = useState(false);
  const { busy, error, run } = useAction();
  useTitle("Connexion");
  function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const body = Object.fromEntries(new FormData(e.currentTarget));
    void run(async () => onSignedIn(await call<Account>("POST", register ? "/accounts" : "/session", body)));
  }
  return (
    <main className="auth">
      <div>
        <p className="brand">Loupe</p>
        <h1>Retrouvez <mark>la phrase exacte</mark> dans tous vos documents</h1>
        <p>PDF, Word, pages web : déposez vos fichiers, puis cherchez comme vous parlez.</p>
      </div>
      <form onSubmit={submit} key={String(register)}>
        <h2>{register ? "Créer un compte" : "Se connecter"}</h2>
        {register ? (
          <>
            <label>Votre nom<input name="name" required maxLength={60} autoComplete="name" /></label>
            <label>Adresse e-mail<input name="email" type="email" required maxLength={254} autoComplete="email" /></label>
          </>
        ) : <label>Adresse e-mail<input name="email" type="email" required autoComplete="username" /></label>}
        <label>Mot de passe<input name="password" type="password" required minLength={register ? 10 : undefined} autoComplete={register ? "new-password" : "current-password"} />{register && <small>10 caractères au moins.</small>}</label>
        <ErrorText error={error} />
        <button className="primary" disabled={busy}>{register ? "Créer mon compte" : "Me connecter"}</button>
        <button type="button" className="link" onClick={() => setRegister(!register)}>{register ? "J'ai déjà un compte" : "Créer un compte"}</button>
      </form>
    </main>
  );
}
