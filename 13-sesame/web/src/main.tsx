import "@fontsource-variable/figtree";
import "./style.css";
import { StrictMode, useCallback, useEffect, useState } from "react";
import { createRoot } from "react-dom/client";
import { ApplicationsPage, SecurityPage, SessionsPage } from "./Account";
import { ClientsPage, JournalPage, PeoplePage } from "./Admin";
import { call, ErrorText, go, setSignedOutHandler, useAction, useLocation, useTitle } from "./lib";
import { ConfirmDialog, DevicePage, Doorway, LogoutPage, type Me, RequestPage, SignIn, WelcomePage } from "./Login";

function App() {
  const [me, setMe] = useState<Me | null>();
  const [error, setError] = useState<unknown>();
  const { pathname, searchParams } = useLocation();
  const reload = useCallback(async () => { setError(undefined); await call<{ me?: Me }>("GET", "/session").then((s) => setMe(s.me ?? null)).catch(setError); }, []);
  useEffect(() => { setSignedOutHandler(() => setMe(null)); void reload(); }, [reload]);
  const request = searchParams.get("demande");
  if (pathname === "/erreur") return <Doorway title="Connexion impossible"><p>{searchParams.get("raison") === "retour" ? `${searchParams.get("application") ?? "L'application"} demande à vous renvoyer vers une adresse qui n'est pas la sienne. Par prudence, rien n'a été transmis.` : "Aucune application connue ne correspond à cette demande."} Prévenez les personnes qui s'en occupent.</p></Doorway>;
  if (pathname === "/deconnecte") return <Doorway title="Vous êtes déconnecté"><p>À bientôt.</p><div><a className="button" href="/">Me reconnecter</a></div></Doorway>;
  if (pathname === "/bienvenue") return <WelcomePage onDone={() => { void reload().then(() => go("/securite", true)); }} />;
  if (pathname === "/connexion" && request) return <RequestPage key={request} token={request} reload={reload} />;
  if (pathname === "/deconnexion" && request) return <LogoutPage token={request} reload={reload} />;
  if (error && !me) return <Doorway title="Connexion"><ErrorText error={error} /><div><button onClick={() => void reload()}>Réessayer</button></div></Doorway>;
  if (me === undefined) return null;
  if (!me) return <Doorway title={pathname === "/appareil" ? "Connectez-vous d'abord" : "Connexion"}><SignIn onDone={() => void reload()} /></Doorway>;
  if (pathname === "/appareil") return <DevicePage />;
  return <Inside me={me} reload={reload} signedOut={() => { go("/"); setMe(null); }} />;
}

function Inside({ me, reload, signedOut }: { me: Me; reload: () => Promise<void>; signedOut: () => void }) {
  const { pathname } = useLocation();
  const { busy, run } = useAction();
  const at = pathname === "/" || pathname === "/connexion" ? "/securite" : pathname;
  const link = (href: string, text: string) => <a href={href} aria-current={at === href ? "page" : undefined}>{text}</a>;
  return (
    <>
      <a className="skip" href="#contenu">Aller au contenu</a>
      <header><div className="bar"><a className="brand" href="/"><img src="/icon.svg" alt="" width={34} height={34} />Sésame</a><p>{me.name}<button className="link" disabled={busy} onClick={() => void run(async () => { await call("DELETE", "/session"); signedOut(); })}>Se déconnecter</button></p></div></header>
      <div className="frame">
        <nav aria-label="Principale"><p>Mon compte</p>{link("/securite", "Sécurité")}{link("/sessions", "Sessions et activité")}{link("/applications", "Applications")}
          {me.admin && <><p>Administration</p>{link("/admin/personnes", "Personnes")}{link("/admin/applications", "Applications raccordées")}{link("/admin/journal", "Journal")}</>}</nav>
        <main id="contenu" tabIndex={-1}>
          {at === "/securite" ? <SecurityPage changed={reload} /> : at === "/sessions" ? <SessionsPage changed={reload} /> : at === "/applications" ? <ApplicationsPage />
            : me.admin && at === "/admin/personnes" ? <PeoplePage me={me.id} /> : me.admin && at === "/admin/applications" ? <ClientsPage /> : me.admin && at === "/admin/journal" ? <JournalPage /> : <Missing />}
        </main>
      </div>
      <ConfirmDialog me={me} reload={reload} />
    </>
  );
}

function Missing() {
  useTitle("Introuvable");
  return <><h1>Introuvable</h1><p>Cette page n'existe pas.</p><p><a href="/">Voir mon compte</a></p></>;
}

createRoot(document.getElementById("root")!).render(<StrictMode><App /></StrictMode>);
