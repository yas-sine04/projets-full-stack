import { type FormEvent, useState } from "react";
import { api } from "./api";
import { ErrorText, useAction } from "./ui";

export function Auth({ onSignedIn }: { onSignedIn: (email: string) => void }) {
  const [register, setRegister] = useState(false);
  const { busy, error, run } = useAction();
  function onSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    const body = { email: String(data.get("email")), password: String(data.get("password")) };
    void run(async () => onSignedIn((await (register ? api.register(body) : api.login(body))).email));
  }
  return (
    <main className="auth">
      <div>
        <p className="brand">Tournée</p>
        <h1>Le bon ordre pour livrer tout le monde à l'heure</h1>
        <p>Indiquez vos livraisons, leurs horaires et vos véhicules. Tournée répartit le travail et raccourcit la route.</p>
      </div>
      <form onSubmit={onSubmit} key={String(register)}>
        <h2>{register ? "Créer un compte" : "Se connecter"}</h2>
        <label>Adresse e-mail<input name="email" type="email" required maxLength={254} autoComplete="email" /></label>
        <label>Mot de passe
          <input name="password" type="password" required minLength={register ? 10 : undefined} maxLength={200} autoComplete={register ? "new-password" : "current-password"} />
          {register && <small>10 caractères au moins.</small>}
        </label>
        <ErrorText error={error} />
        <button className="primary" disabled={busy}>{register ? "Créer mon compte" : "Me connecter"}</button>
        <button type="button" className="link" onClick={() => setRegister(!register)}>{register ? "J'ai déjà un compte" : "Créer un compte"}</button>
      </form>
    </main>
  );
}
