import "@fontsource-variable/atkinson-hyperlegible-next";
import "./style.css";
import { StrictMode, useEffect, useState } from "react";
import { createRoot } from "react-dom/client";
import { Auth } from "./Auth";
import { CollectionPage, CollectionsPage } from "./Collections";
import { DocumentPage } from "./Document";
import { call, ErrorText, go, setSignedOutHandler, useLocation } from "./lib";
import { SearchBox, SearchPage } from "./Search";
import type { Account } from "./types";

function App() {
  const [account, setAccount] = useState<Account | null>();
  const [failure, setFailure] = useState<unknown>();
  const { pathname } = useLocation();
  useEffect(() => {
    setSignedOutHandler(() => setAccount(null));
    call<Partial<Account>>("GET", "/session").then((s) => setAccount(s.id === undefined ? null : (s as Account))).catch(setFailure);
  }, []);
  if (failure) return <main className="page"><ErrorText error={failure} /><div><button onClick={() => location.reload()}>Réessayer</button></div></main>;
  if (account === undefined) return null;
  // L'adresse demandée est gardée : on y arrive une fois connecté.
  if (!account) return <Auth onSignedIn={setAccount} />;
  return (
    <>
      <a className="skip" href="#contenu">Aller au contenu</a>
      <header className="top">
        <a className="brand" href="/">Loupe</a>
        {pathname !== "/" && <SearchBox />}
        <nav aria-label="Principal"><a href="/collections" aria-current={pathname.startsWith("/collections") ? "page" : undefined}>Collections</a><span>{account.name}</span><button className="link" onClick={() => void call("DELETE", "/session").then(() => { setAccount(null); go("/"); }).catch(setFailure)}>Se déconnecter</button></nav>
      </header>
      <div id="contenu" tabIndex={-1}><Page path={pathname} account={account} /></div>
    </>
  );
}

function Page({ path, account }: { path: string; account: Account }) {
  const [, page, id] = path.split("/");
  const number = /^\d{1,15}$/.test(id ?? "") ? Number(id) : undefined;
  if (path === "/") return <SearchPage />;
  if (page === "collections" && !id) return <CollectionsPage />;
  if (page === "collections" && number) return <CollectionPage id={number} account={account} />;
  if (page === "documents" && number) return <DocumentPage key={number} id={number} />;
  return <main className="page"><h1>Page introuvable</h1><p><a href="/">Revenir à la recherche</a></p></main>;
}

createRoot(document.getElementById("root")!).render(<StrictMode><App /></StrictMode>);
