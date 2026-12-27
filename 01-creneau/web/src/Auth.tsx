import { useState } from "react";
import { api, type User } from "./api";
import { messageOf, useSubmit } from "./hooks";

export function Auth({ onSignedIn }: { onSignedIn: (user: User) => void }) {
  const [registering, setRegistering] = useState(false);
  const { busy, error, submit } = useSubmit();

  return (
    <main className="auth">
      <div className="auth-intro">
        <p className="brand">Créneau</p>
        <h1>Une salle, un horaire, c'est réservé.</h1>
        <p>Consultez les disponibilités du jour et bloquez votre salle de réunion.</p>
      </div>
      <form
        key={String(registering)}
        onSubmit={(e) => {
          e.preventDefault();
          const form = new FormData(e.currentTarget);
          const text = (name: string) => String(form.get(name) ?? "");
          const login = { email: text("email"), password: text("password") };
          void submit(async () => {
            const { user } = await (registering ? api.register({ ...login, name: text("name") }) : api.login(login));
            onSignedIn(user);
          });
        }}
      >
        <h2>{registering ? "Créer un compte" : "Se connecter"}</h2>
        {registering && (
          <label>
            Nom
            <input name="name" required maxLength={80} autoComplete="name" />
          </label>
        )}
        <label>
          Adresse e-mail
          <input name="email" type="email" required autoComplete="email" />
        </label>
        <label>
          Mot de passe
          <input
            name="password"
            type="password"
            required
            minLength={registering ? 10 : undefined}
            autoComplete={registering ? "new-password" : "current-password"}
          />
          {registering && <small>10 caractères minimum</small>}
        </label>
        {error !== undefined && <p role="alert" className="error">{messageOf(error)}</p>}
        <button className="primary" disabled={busy}>{registering ? "Créer mon compte" : "Me connecter"}</button>
        <button type="button" className="link" onClick={() => setRegistering(!registering)}>
          {registering ? "J'ai déjà un compte" : "Créer un compte"}
        </button>
      </form>
    </main>
  );
}
