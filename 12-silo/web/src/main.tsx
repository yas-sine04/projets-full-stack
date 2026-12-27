import "@fontsource-variable/ibm-plex-sans";
import "./style.css";
import { type FormEvent, StrictMode, useCallback, useEffect, useState } from "react";
import { createRoot } from "react-dom/client";
import { BucketPage } from "./BucketPage";
import { BucketsPage } from "./BucketsPage";
import { DisksPage } from "./DisksPage";
import { KeysPage } from "./KeysPage";
import { call, ErrorText, go, setSignedOutHandler, useAction, useData, useLocation, useTitle } from "./lib";
import { SettingsPage } from "./SettingsPage";
import type { Bucket, Me } from "./types";

function SignIn({ onSignedIn }: { onSignedIn: (me: Me) => void }) {
  const { busy, error, run } = useAction();
  useTitle("Connexion");
  const submit = (e: FormEvent<HTMLFormElement>) => { e.preventDefault(); const body = Object.fromEntries(new FormData(e.currentTarget)); void run(async () => onSignedIn(await call<Me>("POST", "/session", body))); };
  return (
    <main className="door">
      <img src="/-/icon.svg" alt="" width={56} height={56} />
      <h1>Silo</h1>
      <p>Connectez-vous avec la clé d'accès que vous donnez à vos programmes.</p>
      <form className="stack" onSubmit={submit}>
        <label>Clé d'accès<input name="key" required autoComplete="username" spellCheck={false} /></label>
        <label>Secret<input name="secret" type="password" required autoComplete="current-password" /></label>
        <ErrorText error={error} />
        <div><button className="primary" disabled={busy}>Me connecter</button></div>
      </form>
    </main>
  );
}

function App() {
  const [me, setMe] = useState<Me | null>();
  const [error, setError] = useState<unknown>();
  const start = useCallback(() => { setError(undefined); call<Partial<Me>>("GET", "/session").then((s) => setMe(s.id ? (s as Me) : null)).catch(setError); }, []);
  useEffect(() => { setSignedOutHandler(() => setMe(null)); start(); }, [start]);
  if (error) return <main className="door"><ErrorText error={error} /><div><button onClick={start}>Réessayer</button></div></main>;
  if (me === undefined) return null;
  return me ? <Inside me={me} onSignedOut={() => setMe(null)} /> : <SignIn onSignedIn={setMe} />;
}

function Inside({ me, onSignedOut }: { me: Me; onSignedOut: () => void }) {
  const buckets = useData<Bucket[]>("/buckets");
  const { pathname } = useLocation();
  const { busy, run } = useAction();
  const [, , root, name, section] = pathname.split("/").map(decodeURIComponent);
  useEffect(() => { void buckets.reload(); }, [pathname]); // eslint-disable-line react-hooks/exhaustive-deps
  const link = (href: string, text: string, on: boolean) => <a href={href} aria-current={on ? "page" : undefined}>{text}</a>;
  const bucket = buckets.data?.find((b) => b.name === name);
  return (
    <div className="frame">
      <a className="skip" href="#contenu">Aller au contenu</a>
      <header>
        <a className="brand" href="/-/"><img src="/-/icon.svg" alt="" width={30} height={30} />Silo</a>
        <nav aria-label="Principale">
          {link("/-/", "Compartiments", root === "")}
          <ul className="sub">{buckets.data?.map((b) => <li key={b.name}>{link(`/-/c/${b.name}`, b.name, root === "c" && b.name === name)}</li>)}</ul>
          {me.admin && link("/-/disques", "Disques", root === "disques")}
          {me.admin && link("/-/cles", "Clés d'accès", root === "cles")}
        </nav>
        <p className="who">{me.name}<button className="link" disabled={busy} onClick={() => void run(async () => { await call("DELETE", "/session"); go("/-/"); onSignedOut(); })}>Se déconnecter</button></p>
      </header>
      <main id="contenu" tabIndex={-1}>
        {root === "" ? <BucketsPage buckets={buckets} me={me} />
          : root === "c" ? bucket ? section === "reglages" && me.admin ? <SettingsPage key={bucket.name} bucket={bucket} reload={buckets.reload} /> : <BucketPage key={bucket.name} bucket={bucket} me={me} changed={buckets.reload} />
            : buckets.data ? <Missing text="Ce compartiment n'existe pas, ou votre clé n'y a pas accès." /> : <ErrorText error={buckets.error} />
          : root === "disques" && me.admin ? <DisksPage />
          : root === "cles" && me.admin ? <KeysPage me={me} buckets={buckets.data ?? []} />
          : <Missing text="Cette page n'existe pas." />}
      </main>
    </div>
  );
}

function Missing({ text }: { text: string }) {
  useTitle("Introuvable");
  return <><h1>Introuvable</h1><p>{text}</p><p><a href="/-/">Voir les compartiments</a></p></>;
}

createRoot(document.getElementById("root")!).render(<StrictMode><App /></StrictMode>);
