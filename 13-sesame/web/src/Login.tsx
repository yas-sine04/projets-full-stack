import { type FormEvent, type ReactNode, useEffect, useRef, useState } from "react";
import { ApiError, call, ErrorText, setConfirmHandler, useAction, useData, useLocation, useTitle } from "./lib";
import { signInWithPasskey, supported } from "./passkeys";
import { SCOPES } from "./words";

export interface Me { id: string; name: string; email: string; admin: boolean; second: boolean; strong: boolean }

/** Les pages où l'on passe : le fond de graines, et une seule question à la fois. */
export function Doorway({ title, children }: { title: string; children: ReactNode }) {
  useTitle(title);
  return <div className="doorway"><main><a className="brand" href="/"><img src="/icon.svg" alt="" width={34} height={34} />Sésame</a><h1>{title}</h1>{children}</main></div>;
}

export function SecondStep({ ticket, onDone, onExpired }: { ticket: string; onDone: () => void; onExpired: () => void }) {
  const { busy, error, run } = useAction();
  const submit = (e: FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    const code = new FormData(e.currentTarget).get("code");
    void run(async () => { await call("POST", "/login/second", { ticket, code }); onDone(); });
  };
  const expired = error instanceof ApiError && error.code === "EXPIRED";
  return (
    <form className="stack" onSubmit={submit}>
      <label>Code de votre application<input name="code" required autoFocus inputMode="numeric" autoComplete="one-time-code" spellCheck={false} maxLength={20} /></label>
      <p className="muted">Téléphone absent ? Un code de secours marche aussi.</p>
      <ErrorText error={error} />
      <div className="row"><button className="primary" disabled={busy || expired}>Vérifier</button><button type="button" className="quiet" onClick={onExpired}>Recommencer</button></div>
    </form>
  );
}

export function SignIn({ email, fixed, onDone }: { email?: string; fixed?: boolean; onDone: () => void }) {
  const [ticket, setTicket] = useState<string>();
  const { busy, error, run } = useAction();
  if (ticket) return <SecondStep ticket={ticket} onDone={onDone} onExpired={() => setTicket(undefined)} />;
  const submit = (e: FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    const body = Object.fromEntries(new FormData(e.currentTarget));
    void run(async () => { const r = await call<{ ticket?: string }>("POST", "/login", body); if (r.ticket) setTicket(r.ticket); else onDone(); });
  };
  return (
    <div className="stack">
      {supported() && <><button className="primary large" disabled={busy} onClick={() => void run(async () => { await signInWithPasskey(); onDone(); })}>Utiliser une clé d'accès</button><p className="or">ou avec votre mot de passe</p></>}
      <form className="stack" onSubmit={submit}>
        <label>Adresse e-mail<input name="email" type="email" required defaultValue={email} readOnly={fixed} autoComplete="username" /></label>
        <label>Mot de passe<input name="password" type="password" required autoComplete="current-password" /></label>
        <ErrorText error={error} />
        <div><button disabled={busy}>Continuer</button></div>
      </form>
      <p className="muted">Mot de passe oublié ? Demandez un nouveau lien à l'administration.</p>
    </div>
  );
}

interface Pending { redirect?: string; step: "LOGIN" | "FORBIDDEN" | "STRONGER" | "ENROLL" | "CONSENT"; application: string; scopes: string[]; already: string[]; site: string; hint?: string; user?: { id: string; name: string; email: string } }

/** Une application attend au bout. */
export function RequestPage({ token, reload }: { token: string; reload: () => Promise<void> }) {
  const [state, setState] = useState<Pending>();
  const [other, setOther] = useState(false);
  const { busy, error, run } = useAction();
  const ask = (body?: object) => run(async () => {
    const next = await call<Pending>("POST", `/requests/${token}`, body);
    if (next.redirect) location.replace(next.redirect);
    else { setOther(false); setState(next); }
  });
  const asked = useRef(false);
  // En développement, React monte les composants deux fois ; cette question peut conclure la demande, donc une seule suffit.
  useEffect(() => { if (!asked.current) { asked.current = true; void ask(); } }, []); // eslint-disable-line react-hooks/exhaustive-deps
  const signedIn = () => { void reload(); void ask(); };
  if (!state) return <Doorway title="Connexion">{error ? <ErrorText error={error} /> : <p role="status">Un instant…</p>}</Doorway>;
  const { application: app, user } = state;
  const refuse = <button disabled={busy} onClick={() => void ask({ allow: false })}>Retourner à {app}</button>;
  if (state.step === "LOGIN" || other) return <Doorway title={`Se connecter à ${app}`}><SignIn email={state.hint ?? (other ? undefined : user?.email)} onDone={signedIn} /><ErrorText error={error} /></Doorway>;
  if (state.step === "FORBIDDEN") return <Doorway title="Accès réservé"><p>Le compte {user!.email} n'a pas accès à {app}. Demandez à l'administration de vous ajouter au bon groupe.</p><div className="row">{refuse}<button className="quiet" onClick={() => setOther(true)}>Changer de compte</button></div></Doorway>;
  if (state.step === "STRONGER") return <Doorway title="Une vérification de plus"><p>{app} demande plus qu'un mot de passe. Utilisez votre clé d'accès.</p><SignIn email={user!.email} onDone={signedIn} /></Doorway>;
  if (state.step === "ENROLL") return <Doorway title="Une protection de plus"><p>{app} demande une double vérification, et votre compte n'en a pas encore. Ajoutez une clé d'accès ou une application de codes, puis revenez ici.</p><div className="row"><a className="button primary" href="/securite" target="_blank" rel="noreferrer">Protéger mon compte</a><button disabled={busy} onClick={() => void ask()}>C'est fait</button></div></Doorway>;
  return (
    <Doorway title={`Laisser entrer ${app} ?`}>
      <p>{app} pourra :</p>
      <ul className="scopes">{state.scopes.map((s) => <li key={s}>{SCOPES[s]}{state.already.includes(s) && <span className="muted"> (déjà accordé)</span>}</li>)}</ul>
      <p>Vous serez ensuite renvoyé vers <strong>{state.site}</strong>. Vous pourrez retirer cet accès quand vous voudrez.</p>
      <ErrorText error={error} />
      <div className="row"><button className="primary" disabled={busy} onClick={() => void ask({ allow: true, user: user!.id })}>Autoriser</button><button disabled={busy} onClick={() => void ask({ allow: false })}>Refuser</button></div>
      <p className="as">Connecté avec {user!.email}. <button className="link" onClick={() => setOther(true)}>Changer de compte</button></p>
    </Doorway>
  );
}

export function LogoutPage({ token, reload }: { token: string; reload: () => Promise<void> }) {
  const { busy, error, run } = useAction();
  return (
    <Doorway title="Se déconnecter ?">
      <p>Toutes les applications ouvertes avec ce compte dans ce navigateur seront prévenues.</p>
      <ErrorText error={error} />
      <div className="row"><button className="primary" disabled={busy} onClick={() => void run(async () => { const r = await call<{ redirect: string }>("POST", `/logout/${token}`); await reload(); location.replace(r.redirect); })}>Me déconnecter</button><a className="button" href="/">Rester connecté</a></div>
    </Doorway>
  );
}

export function DevicePage() {
  const { searchParams } = useLocation();
  const [code, setCode] = useState(searchParams.get("code") ?? "");
  const [found, setFound] = useState<{ application: string; scopes: string[]; code: string }>();
  const [answer, setAnswer] = useState<boolean>();
  const { busy, error, run } = useAction();
  const reply = (allow: boolean) => run(async () => { await call("POST", `/devices/${encodeURIComponent(found!.code)}`, { allow }); setAnswer(allow); });
  if (answer !== undefined) return <Doorway title={answer ? "Appareil connecté" : "Connexion refusée"}><p>{answer ? "Vous pouvez fermer cette page et retourner sur l'appareil." : "L'appareil n'a reçu aucun accès."}</p></Doorway>;
  if (found) return (
    <Doorway title={`Connecter ${found.application} ?`}>
      <p>Vérifiez que l'appareil affiche bien ce code. S'il vient d'un message ou d'un appel, refusez.</p>
      <p className="code-display">{found.code}</p>
      <p>{found.application} pourra :</p><ul className="scopes">{found.scopes.map((s) => <li key={s}>{SCOPES[s]}</li>)}</ul>
      <ErrorText error={error} />
      <div className="row"><button className="primary" disabled={busy} onClick={() => void reply(true)}>Connecter l'appareil</button><button disabled={busy} onClick={() => void reply(false)}>Refuser</button></div>
    </Doorway>
  );
  return (
    <Doorway title="Connecter un appareil">
      <form className="stack" onSubmit={(e) => { e.preventDefault(); void run(async () => setFound(await call("POST", `/devices/${encodeURIComponent(code)}`))); }}>
        <label>Code affiché par l'appareil<input value={code} onChange={(e) => setCode(e.target.value)} required maxLength={12} autoComplete="off" autoCapitalize="characters" spellCheck={false} placeholder="BCDF-GHJK" /></label>
        <ErrorText error={error} /><div><button className="primary" disabled={busy}>Continuer</button></div>
      </form>
    </Doorway>
  );
}

export function WelcomePage({ onDone }: { onDone: () => void }) {
  // Après le # : ce secret n'est envoyé ni au serveur dans l'adresse, ni aux journaux d'un proxy.
  const [token] = useState(() => location.hash.slice(1));
  const link = useData<{ name: string; email: string; first: boolean }>(`/links/${encodeURIComponent(token)}`);
  const [ticket, setTicket] = useState<string>();
  const { busy, error, run } = useAction();
  if (ticket) return <Doorway title="Votre code"><SecondStep ticket={ticket} onDone={onDone} onExpired={onDone} /></Doorway>;
  if (!link.data) return <Doorway title="Bienvenue">{link.error ? <ErrorText error={link.error} /> : <p role="status">Un instant…</p>}</Doorway>;
  return (
    <Doorway title={link.data.first ? `Bienvenue, ${link.data.name}` : "Nouveau mot de passe"}>
      <form className="stack" onSubmit={(e) => { e.preventDefault(); const password = new FormData(e.currentTarget).get("password"); void run(async () => { const r = await call<{ ticket?: string }>("POST", `/links/${encodeURIComponent(token)}`, { password }); if (r.ticket) setTicket(r.ticket); else onDone(); }); }}>
        <label>Adresse e-mail<input value={link.data.email} readOnly autoComplete="username" /></label>
        <label>Mot de passe<input name="password" type="password" required minLength={10} maxLength={200} autoComplete="new-password" aria-describedby="regle" /></label>
        <p id="regle" className="muted">10 caractères au moins. Une phrase est facile à retenir et difficile à deviner.</p>
        <ErrorText error={error} /><div><button className="primary" disabled={busy}>Enregistrer</button></div>
      </form>
    </Doorway>
  );
}

/** Fenêtre « confirmez votre identité », ouverte quand le serveur la réclame pour un geste sensible. */
export function ConfirmDialog({ me, reload }: { me: Me; reload: () => Promise<void> }) {
  const dialog = useRef<HTMLDialogElement>(null);
  const settle = useRef<(ok: boolean) => void>(undefined);
  const [open, setOpen] = useState(0);
  useEffect(() => {
    setConfirmHandler(() => new Promise((resolve) => { settle.current?.(false); settle.current = resolve; setOpen((n) => n + 1); if (!dialog.current?.open) dialog.current?.showModal(); }));
    return () => setConfirmHandler(async () => false);
  }, []);
  const finish = (ok: boolean) => { const s = settle.current; settle.current = undefined; dialog.current?.close(); s?.(ok); };
  return (
    <dialog ref={dialog} aria-labelledby="confirmer" onClose={() => finish(false)}>
      <h2 id="confirmer">Confirmez que c'est bien vous</h2>
      <p>{me.second ? "Ce réglage protège votre compte : utilisez votre clé d'accès, ou votre mot de passe et un code." : "Ce réglage protège votre compte, et votre connexion date un peu."}</p>
      {open > 0 && <SignIn key={open} email={me.email} fixed onDone={() => { void reload(); finish(true); }} />}
      <div><button className="quiet" onClick={() => finish(false)}>Annuler</button></div>
    </dialog>
  );
}
