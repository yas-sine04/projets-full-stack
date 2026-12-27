import { type FormEvent, useState } from "react";
import { type Account, api } from "./api";
import { ErrorText, useAction } from "./ui";

export function Auth({ invited, onSignedIn }: { invited: boolean; onSignedIn: (account: Account) => void }) {
  const [register, setRegister] = useState(false);
  const { busy, error, run } = useAction();
  function onSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    const field = (name: string) => String(data.get(name) ?? "");
    const body = { email: field("email"), password: field("password") };
    void run(async () => onSignedIn(await (register ? api.register({ ...body, name: field("name") }) : api.login(body))));
  }
  return (
    <main className="auth">
      <div>
        <p className="brand">Carreau</p>
        <h1>Comptez ensemble, sur la même feuille</h1>
        <p>Un tableur où chacun voit les formules des autres se recalculer en direct.</p>
      </div>
      <form onSubmit={onSubmit} key={String(register)}>
        <h2>{register ? "Créer un compte" : "Se connecter"}</h2>
        {invited && <p className="callout">Quelqu'un a partagé un classeur avec vous. {register ? "Créez un compte" : "Connectez-vous"} pour l'ouvrir.</p>}
        {register && <label>Votre nom<input name="name" required maxLength={60} autoComplete="name" /></label>}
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
