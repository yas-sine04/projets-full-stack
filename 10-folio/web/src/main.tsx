import "@fontsource-variable/public-sans";
import "./style.css";
import { type FormEvent, StrictMode, useEffect, useState } from "react";
import { createRoot } from "react-dom/client";
import { AccountsPage, LedgerPage } from "./Accounts";
import { Auth } from "./Auth";
import { BankPage } from "./Bank";
import { EntriesPage, EntryPage } from "./Entries";
import { call, ErrorText, go, Loaded, setSignedOutHandler, today, useAction, useData, useLocation, useTitle } from "./lib";
import { ReportsPage } from "./Reports";
import { SettingsPage } from "./Settings";
import { type Account, type Book, type Role, ROLES, type Year } from "./types";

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
  const [, root, id, section, item] = pathname.split("/");
  return (
    <>
      <a className="skip" href="#contenu">Aller au contenu</a>
      <header className="top"><a className="brand" href="/">Folio</a><nav aria-label="Compte"><span>{account.name}</span><button className="link" onClick={() => void call("DELETE", "/session").then(() => { setAccount(null); go("/"); }).catch(setFailure)}>Se déconnecter</button></nav></header>
      <main id="contenu" tabIndex={-1} className="page">{pathname === "/" ? <Home /> : root === "b" && /^\d{1,15}$/.test(id ?? "") ? <BookPage key={id} id={Number(id)} section={section ?? "ecritures"} item={item} account={account} /> : <Unknown />}</main>
    </>
  );
}

const Unknown = () => <><h1>Page introuvable</h1><p><a href="/">Voir mes comptabilités</a></p></>;

function Home() {
  const list = useData<{ id: number; name: string; role: Role }[]>("/books");
  const { busy, error, run } = useAction();
  const year = today().slice(0, 4);
  useTitle("Comptabilités");
  return (
    <>
      <h1>Vos comptabilités</h1>
      <Loaded from={list}>{(all) => all.length === 0 ? <p className="empty">Aucune pour l'instant. Créez celle de votre entreprise ou de votre association.</p> : <ul className="rows">{all.map((b) => <li key={b.id} className="line"><a className="strong" href={`/b/${b.id}/ecritures`}>{b.name}</a><span className="muted">{ROLES[b.role]}</span></li>)}</ul>}</Loaded>
      <section><h2>Nouvelle comptabilité</h2><form className="row" onSubmit={(e: FormEvent<HTMLFormElement>) => { e.preventDefault(); const body = Object.fromEntries(new FormData(e.currentTarget)); void run(async () => go(`/b/${(await call<{ id: number }>("POST", "/books", body)).id}/ecritures`)); }}>
        <label>Nom<input name="name" required maxLength={100} autoComplete="off" /></label><label>Premier jour de l'exercice<input name="starts" type="date" required defaultValue={`${year}-01-01`} /></label><label>Dernier jour<input name="ends" type="date" required defaultValue={`${year}-12-31`} /></label><button className="primary" disabled={busy}>Créer</button></form><ErrorText error={error} /></section>
    </>
  );
}

const TABS = [["ecritures", "Écritures"], ["banque", "Banque"], ["comptes", "Comptes"], ["etats", "Bilan et résultat"], ["reglages", "Réglages"]] as const;
const nameOf = (y: Year) => y.starts.endsWith("-01-01") && y.ends.endsWith("-12-31") && y.starts.slice(0, 4) === y.ends.slice(0, 4) ? y.starts.slice(0, 4) : `${y.starts.slice(5, 7)}/${y.starts.slice(0, 4)} à ${y.ends.slice(5, 7)}/${y.ends.slice(0, 4)}`;

function BookPage({ id, section, item, account }: { id: number; section: string; item?: string; account: Account }) {
  const { searchParams, pathname } = useLocation();
  const data = useData<Book>(`/books/${id}`);
  return <Loaded from={data}>{(book) => {
    const now = today();
    const year = book.years.find((y) => String(y.id) === searchParams.get("annee")) ?? book.years.find((y) => y.starts <= now && now <= y.ends) ?? book.years[0]!;
    const context = { book, year, canEdit: book.role !== "READER", reload: data.reload };
    // L'exercice d'une écriture isolée est le sien : le choix ne s'applique pas.
    const single = section === "ecritures" && item;
    return (
      <>
        <header className="book"><h1>{book.name}</h1>
          {!single && <label className="year">Exercice<select value={year.id} onChange={(e) => go(`${pathname}?annee=${e.target.value}`)}>{book.years.map((y) => <option key={y.id} value={y.id}>{nameOf(y)}{y.closedAt ? " (clos)" : ""}</option>)}</select></label>}
          <nav aria-label="Comptabilité">{TABS.map(([key, name]) => <a key={key} href={`/b/${id}/${key}?annee=${year.id}`} aria-current={section === key ? "page" : undefined}>{name}</a>)}</nav></header>
        {section === "ecritures" && (item ? /^\d{1,15}$/.test(item) ? <EntryPage key={item} {...context} id={Number(item)} /> : <Unknown /> : <EntriesPage key={year.id} {...context} />)}
        {section === "banque" && <BankPage {...context} />}
        {section === "comptes" && (item ? <LedgerPage key={`${year.id}-${item}`} {...context} number={item} /> : <AccountsPage {...context} />)}
        {section === "etats" && <ReportsPage {...context} />}
        {section === "reglages" && <SettingsPage {...context} account={account} />}
        {!TABS.some(([key]) => key === section) && <Unknown />}
      </>
    );
  }}</Loaded>;
}

createRoot(document.getElementById("root")!).render(<StrictMode><App /></StrictMode>);
