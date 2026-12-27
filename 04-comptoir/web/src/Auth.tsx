import type { FormEvent } from "react";
import { api, type User } from "./api";
import { ErrorText, Link, navigate, useSubmit } from "./ui";

export function Auth({ register, onSignedIn }: { register: boolean; onSignedIn: (user: User) => void }) {
  const { busy, error, submit } = useSubmit();
  const wanted = new URLSearchParams(location.search).get("retour");
  // Uniquement un chemin interne connu : pas de redirection vers un autre site.
  const back = wanted && /^\/(panier|gestion|commandes(\/\d+)?)$/.test(wanted) ? wanted : "/";
  const query = back === "/" ? "" : `?retour=${back}`;

  function onSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    const field = (name: string) => String(data.get(name) ?? "");
    void submit(async () => {
      const body = { email: field("email"), password: field("password") };
      const { user } = register ? await api.register({ ...body, name: field("name") }) : await api.login(body);
      onSignedIn(user);
      navigate(back, true);
    });
  }

  return (
    <section className="auth">
      <h1>{register ? "Créer un compte" : "Se connecter"}</h1>
      <form onSubmit={onSubmit} key={String(register)}>
        {register && <label>Nom<input name="name" required maxLength={80} autoComplete="name" /></label>}
        <label>Adresse e-mail<input name="email" type="email" required maxLength={254} autoComplete="email" /></label>
        <label>Mot de passe
          <input name="password" type="password" required minLength={register ? 10 : undefined} maxLength={72} autoComplete={register ? "new-password" : "current-password"} />
          {register && <small>10 caractères au moins.</small>}
        </label>
        <ErrorText error={error} />
        <button className="primary" disabled={busy}>{register ? "Créer mon compte" : "Me connecter"}</button>
      </form>
      <p>{register ? <>Déjà client ? <Link href={`/connexion${query}`}>Se connecter</Link></> : <>Première commande ? <Link href={`/inscription${query}`}>Créer un compte</Link></>}</p>
    </section>
  );
}
