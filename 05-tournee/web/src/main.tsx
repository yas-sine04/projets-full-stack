import "@fontsource-variable/atkinson-hyperlegible-next";
import "./style.css";
import { StrictMode, useEffect, useState } from "react";
import { createRoot } from "react-dom/client";
import { api, setSignedOutHandler } from "./api";
import { Auth } from "./Auth";
import { PlanPage } from "./PlanPage";
import { Plans } from "./Plans";
import { messageOf, useHash } from "./ui";

function App() {
  const [email, setEmail] = useState<string | null>();
  const [failure, setFailure] = useState("");
  const hash = useHash();
  useEffect(() => {
    setSignedOutHandler(() => setEmail(null));
    api.session().then((s) => setEmail(s.email)).catch((e) => setFailure(messageOf(e)));
  }, []);

  if (failure) return <main className="plans"><p role="alert" className="error">{failure}</p><button onClick={() => location.reload()}>Réessayer</button></main>;
  if (email === undefined) return null;
  if (email === null) return <Auth onSignedIn={setEmail} />;
  const id = /^#\/journees\/(\d+)$/.exec(hash)?.[1];
  return (
    <>
      <header>
        <a className="brand" href="#/">Tournée</a>
        <span>{email}</span>
        <button onClick={() => void api.logout().then(() => setEmail(null)).catch((e) => setFailure(messageOf(e)))}>Se déconnecter</button>
      </header>
      {id ? <PlanPage key={id} id={Number(id)} /> : <Plans />}
    </>
  );
}

createRoot(document.getElementById("root")!).render(<StrictMode><App /></StrictMode>);
