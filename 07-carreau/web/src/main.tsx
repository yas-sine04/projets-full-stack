import "@fontsource-variable/red-hat-text";
import "./style.css";
import { StrictMode, useEffect, useState } from "react";
import { createRoot } from "react-dom/client";
import { type Account, api, setSignedOutHandler } from "./api";
import { Auth } from "./Auth";
import { BookPage } from "./BookPage";
import { Books } from "./Books";
import { ErrorText, messageOf, useHash } from "./ui";

/** Ouvre un lien de partage. Le jeton est après le « # » : il n'apparaît donc pas dans les journaux du serveur. */
function Join({ token }: { token: string }) {
  const [error, setError] = useState<unknown>();
  useEffect(() => {
    api.join(token).then(({ id }) => location.replace(`#/classeurs/${id}`)).catch(setError);
  }, [token]);
  return <main className="page"><h1>Classeur partagé</h1>{error ? <><ErrorText error={error} /><p><a href="#/">Revenir à mes classeurs</a></p></> : <p>Ouverture…</p>}</main>;
}

function App() {
  const [account, setAccount] = useState<Account | null>();
  const [failure, setFailure] = useState("");
  const hash = useHash();
  useEffect(() => {
    setSignedOutHandler(() => setAccount(null));
    api.session().then((s) => setAccount(s.id === undefined ? null : s)).catch((e) => setFailure(messageOf(e)));
  }, []);
  const token = /^#\/partage\/([\w-]+)$/.exec(hash)?.[1];

  if (failure) return <main className="page"><p role="alert" className="error">{failure}</p><button onClick={() => location.reload()}>Réessayer</button></main>;
  if (account === undefined) return null;
  if (account === null) return <Auth invited={Boolean(token)} onSignedIn={setAccount} />;
  const id = /^#\/classeurs\/(\d+)$/.exec(hash)?.[1];
  if (id) return <BookPage key={id} id={Number(id)} />;
  return (
    <>
      <header>
        <a className="brand" href="#/">Carreau</a>
        <span>{account.name}</span>
        <button onClick={() => void api.logout().then(() => setAccount(null)).catch((e) => setFailure(messageOf(e)))}>Se déconnecter</button>
      </header>
      {token ? <Join token={token} /> : <Books account={account} />}
    </>
  );
}

createRoot(document.getElementById("root")!).render(<StrictMode><App /></StrictMode>);
