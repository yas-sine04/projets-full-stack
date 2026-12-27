import "@fontsource-variable/schibsted-grotesk";
import "@fontsource-variable/jetbrains-mono";
import "./style.css";
import { StrictMode, useCallback, useEffect, useState } from "react";
import { createRoot } from "react-dom/client";
import { Auth } from "./Auth";
import { BranchesPage, CodePage, CommitPage, CommitsPage, EditPage, FilePage, SearchPage } from "./Code";
import { AccountPage, Home, NewRepo, Notifications } from "./Home";
import { ApiError, call, ErrorText, go, LiveProvider, Loaded, plural, setSignedOutHandler, useData, useLocation } from "./lib";
import { PipelineList, PipelinePage } from "./Pipelines";
import { NewPull, PullPage } from "./Pulls";
import { SettingsPage } from "./Settings";
import { NewTicket, TicketList, TicketPageView } from "./Tickets";
import { type Account, apiOf, type Notice, type Repo, type RepoProps, urlOf } from "./types";

function App() {
  const [account, setAccount] = useState<Account | null>();
  const [failure, setFailure] = useState<unknown>();
  const [unread, setUnread] = useState(0);
  const { pathname, search } = useLocation();
  useEffect(() => {
    setSignedOutHandler(() => setAccount(null));
    call<Partial<Account>>("GET", "/session").then((s) => setAccount(s.id === undefined ? null : (s as Account))).catch(setFailure);
  }, []);
  const signedIn = Boolean(account);
  const count = useCallback(() => { if (signedIn) call<Notice[]>("GET", "/notifications").then((n) => setUnread(n.filter((x) => x.unread).length)).catch(() => {}); }, [signedIn]);
  // Relu à chaque changement de page, et chaque minute quand on reste sur la même.
  useEffect(() => { count(); const timer = setInterval(count, 60_000); return () => clearInterval(timer); }, [count, pathname]);

  if (failure) return <main className="page"><ErrorText error={failure} /><div><button onClick={() => location.reload()}>Réessayer</button></div></main>;
  if (account === undefined) return null;
  const parts = pathname.split("/").filter(Boolean).map((p) => { try { return decodeURIComponent(p); } catch { return p; } });
  const own = parts.length < 2;
  if (!account && own) return <Auth onSignedIn={(a) => { setAccount(a); if (parts[0] === "connexion") go(returnPath(search), true); }} />;
  return (
    <>
      <a className="skip" href="#contenu">Aller au contenu</a>
      <header className="top">
        <a className="brand" href="/">Enclume</a>
        {account ? (
          <nav aria-label="Compte"><a href="/notifications" aria-label={unread ? `Notifications, ${plural(unread, "non lue", "non lues")}` : "Notifications"}>Notifications{unread > 0 && <span className="count">{unread}</span>}</a><a href="/reglages">{account.username}</a><button className="link" onClick={() => void call("DELETE", "/session").then(() => { setAccount(null); go("/"); }).catch(setFailure)}>Se déconnecter</button></nav>
        ) : <nav aria-label="Compte"><a href={`/connexion?retour=${encodeURIComponent(pathname + search)}`}>Se connecter</a></nav>}
      </header>
      <div id="contenu" tabIndex={-1}>
        {!own ? <RepoPages account={account} owner={parts[0]!} name={parts[1]!} rest={parts.slice(2)} />
          : parts[0] === undefined ? <Home /> : parts[0] === "nouveau" ? <NewRepo /> : parts[0] === "reglages" ? <AccountPage account={account!} /> : parts[0] === "notifications" ? <Notifications onRead={count} /> : <Missing />}
      </div>
    </>
  );
}

/** Seulement une page de ce site : l'adresse vient d'un lien que n'importe qui a pu fabriquer. */
function returnPath(search: string) {
  const url = URL.parse(new URLSearchParams(search).get("retour") ?? "/", location.origin);
  return url?.origin === location.origin ? url.pathname + url.search : "/";
}

const Missing = () => <main className="page"><h1>Page introuvable</h1><p><a href="/">Revenir à mes dépôts</a></p></main>;

function RepoPages({ account, owner, name, rest }: { account: Account | null; owner: string; name: string; rest: string[] }) {
  const repo = useData<Repo>(apiOf({ owner, name }));
  const missing = repo.error instanceof ApiError && repo.error.status === 404;
  if (missing) return <main className="page"><h1>Dépôt introuvable</h1><ErrorText error={repo.error} />{!account && <p>S'il est privé, <a href={`/connexion?retour=${encodeURIComponent(location.pathname)}`}>connectez-vous</a>.</p>}</main>;
  return <Loaded from={repo}>{(r) => (
    <LiveProvider path={apiOf(r)}>
      <div className="repo-head">
        <h1><a href={urlOf(r)}>{r.owner}/<strong>{r.name}</strong></a>{r.isPrivate && <span className="tag">Privé</span>}</h1>
        {r.description && <p className="muted">{r.description}</p>}
        <nav className="tabs" aria-label="Dépôt">{TABS.filter((t) => t.path !== "reglages" || r.role === "ADMIN").map((t) => <a key={t.path} href={`${urlOf(r)}${t.path && `/${t.path}`}`} aria-current={t.pages.includes(rest[0] ?? "") ? "page" : undefined}>{t.label}</a>)}</nav>
      </div>
      <main className="page wide"><RepoPage repo={r} account={account} reloadRepo={() => void repo.reload()} rest={rest} /></main>
    </LiveProvider>
  )}</Loaded>;
}

const TABS = [
  { path: "", label: "Code", pages: ["", "fichiers", "fichier", "modifier", "recherche"] },
  { path: "commits", label: "Historique", pages: ["commits", "commit"] },
  { path: "branches", label: "Branches", pages: ["branches"] },
  { path: "tickets", label: "Tickets", pages: ["tickets"] },
  { path: "fusions", label: "Fusions", pages: ["fusions"] },
  { path: "pipelines", label: "Pipelines", pages: ["pipelines"] },
  { path: "reglages", label: "Réglages", pages: ["reglages"] },
];

function RepoPage({ rest: [page = "", item = "", tab = ""], ...props }: RepoProps & { rest: string[] }) {
  const number = /^\d{1,9}$/.test(item) ? Number(item) : undefined;
  switch (page) {
    case "": case "fichiers": return <CodePage {...props} />;
    case "fichier": return <FilePage {...props} />;
    case "modifier": return <EditPage {...props} />;
    case "recherche": return <SearchPage {...props} />;
    case "commits": return <CommitsPage {...props} />;
    case "commit": return <CommitPage {...props} sha={item} />;
    case "branches": return <BranchesPage {...props} />;
    case "tickets": return number ? <TicketPageView key={number} {...props} number={number} /> : item === "nouveau" ? <NewTicket {...props} /> : <TicketList key="t" {...props} pulls={false} />;
    case "fusions": return number ? <PullPage key={number} {...props} number={number} tab={tab} /> : item === "nouvelle" ? <NewPull {...props} /> : <TicketList key="p" {...props} pulls />;
    case "pipelines": return number ? <PipelinePage key={number} {...props} id={number} /> : <PipelineList {...props} />;
    case "reglages": return <SettingsPage {...props} />;
    default: return <Missing />;
  }
}

createRoot(document.getElementById("root")!).render(<StrictMode><App /></StrictMode>);
