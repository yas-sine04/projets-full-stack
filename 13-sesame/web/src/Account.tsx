import { type ReactNode, useState } from "react";
import { encode as qr } from "uqr";
import { call, ErrorText, Loaded, plural, useAction, useData, useTitle } from "./lib";
import { addPasskey, supported } from "./passkeys";
import { day, describe, device, type Event, moment, SCOPES } from "./words";

interface Session { id: string; current: boolean; agent: string; ip: string; createdAt: number; seenAt: number }
interface Account { name: string; email: string; groups: string[]; password: boolean; totp: boolean; recoveryCodes: number; passkeys: { id: string; name: string; synced: boolean; createdAt: number; usedAt: number | null }[]; sessions: Session[] }

export function Section({ title, children }: { title: string; children: ReactNode }) { return <section><h2>{title}</h2>{children}</section>; }

export function SecurityPage({ changed }: { changed: () => Promise<void> }) {
  const account = useData<Account>("/account");
  useTitle("Sécurité");
  const reload = async () => { await Promise.all([account.reload(), changed()]); };
  return <><h1>Sécurité</h1><Loaded from={account}>{(a) => <>
    <p className={a.passkeys.length || a.totp ? "verdict" : "verdict open"}>{a.passkeys.length ? "Votre compte est bien protégé." : a.totp ? "Votre compte est protégé. Une clé d'accès serait plus simple, et déjoue en plus les faux sites." : "Seul un mot de passe protège votre compte. Ajoutez une clé d'accès."}</p>
    <Passkeys account={a} reload={reload} /><Codes account={a} reload={reload} /><Password reload={reload} /><Profile account={a} reload={reload} />
  </>}</Loaded></>;
}

function Passkeys({ account, reload }: { account: Account; reload: () => Promise<void> }) {
  const { busy, error, run } = useAction();
  return (
    <Section title="Clés d'accès">
      <p>Vous vous connectez avec l'empreinte, le visage ou le code de votre appareil. Rien à retenir, et rien qu'un faux site puisse vous soutirer.</p>
      {account.passkeys.length > 0 && <ul className="rows">{account.passkeys.map((p) => <li key={p.id}><div><p className="strong">{p.name}</p><p className="muted">Ajoutée le {day(p.createdAt)}{p.usedAt ? `, utilisée le ${day(p.usedAt)}` : ""}{p.synced && ". Synchronisée entre vos appareils"}</p></div><button disabled={busy} aria-label={`Retirer ${p.name}`} onClick={() => { if (confirm(`Retirer la clé ${p.name} ?`)) void run(async () => { await call("DELETE", `/account/passkeys/${p.id}`); await reload(); }); }}>Retirer</button></li>)}</ul>}
      {supported() ? <form className="inline" onSubmit={(e) => { e.preventDefault(); const form = e.currentTarget; const name = String(new FormData(form).get("name")); void run(async () => { await addPasskey(name); form.reset(); await reload(); }); }}>
        <label>Nom de la clé<input name="name" required maxLength={80} defaultValue={device(navigator.userAgent)} /></label><button className="primary" disabled={busy}>Ajouter une clé</button></form> : <p>Ce navigateur ne les prend pas en charge.</p>}
      <ErrorText error={error} />
    </Section>
  );
}

function Codes({ account, reload }: { account: Account; reload: () => Promise<void> }) {
  const { busy, error, run } = useAction();
  const [setup, setSetup] = useState<{ secret: string; address: string }>();
  const [recovery, setRecovery] = useState<string[]>();
  return (
    <Section title="Application de codes">
      {recovery ? <div className="note"><p className="strong">Vos codes de secours</p><p>Gardez-les hors de votre téléphone. Chacun sert une fois, si vous perdez l'application. Ils ne seront plus montrés.</p><ul className="codes">{recovery.map((c) => <li key={c}>{c}</li>)}</ul><div className="row"><button onClick={() => void navigator.clipboard?.writeText(recovery.join("\n"))}>Copier</button><button className="primary" onClick={() => { setRecovery(undefined); void reload(); }}>Je les ai notés</button></div></div>
        : account.totp ? <><p>Active. Un code vous est demandé après votre mot de passe. {account.recoveryCodes === 0 ? "Il ne vous reste aucun code de secours." : `Il vous reste ${plural(account.recoveryCodes, "code")} de secours.`}</p>
          <div className="row"><button disabled={busy} onClick={() => void run(async () => setRecovery((await call<{ codes: string[] }>("POST", "/account/recovery-codes")).codes))}>Nouveaux codes de secours</button><button disabled={busy} onClick={() => { if (confirm("Retirer l'application de codes ?")) void run(async () => { await call("DELETE", "/account/totp"); await reload(); }); }}>Retirer l'application</button></div></>
        : setup ? <form className="stack" onSubmit={(e) => { e.preventDefault(); const code = new FormData(e.currentTarget).get("code"); void run(async () => { setRecovery((await call<{ codes: string[] }>("POST", "/account/totp/confirm", { code })).codes); setSetup(undefined); }); }}>
          <p>Scannez cette image avec votre application, puis recopiez le code qu'elle affiche.</p><QrCode text={setup.address} /><p>Sans appareil photo, saisissez cette clé : <span className="code">{setup.secret.match(/.{1,4}/g)!.join(" ")}</span></p>
          <label>Code affiché<input name="code" required inputMode="numeric" autoComplete="one-time-code" maxLength={8} /></label><div className="row"><button className="primary" disabled={busy}>Activer</button><button type="button" onClick={() => setSetup(undefined)}>Annuler</button></div></form>
        : <><p>À défaut de clé d'accès : votre téléphone affiche un code, demandé en plus du mot de passe.</p><div><button disabled={busy} onClick={() => void run(async () => setSetup(await call("POST", "/account/totp")))}>Mettre en place</button></div></>}
      <ErrorText error={error} />
    </Section>
  );
}

function QrCode({ text }: { text: string }) {
  const { data, size } = qr(text, { border: 2 });
  return <svg className="qr" viewBox={`0 0 ${size} ${size}`} role="img" aria-label="Code à scanner" shapeRendering="crispEdges"><rect width={size} height={size} fill="#fff" /><path fill="#000" d={data.flatMap((row, y) => row.map((on, x) => (on ? `M${x} ${y}h1v1h-1z` : ""))).join("")} /></svg>;
}

function Password({ reload }: { reload: () => Promise<void> }) {
  const { busy, error, run } = useAction();
  const [done, setDone] = useState(false);
  return (
    <Section title="Mot de passe">
      <form className="inline" onSubmit={(e) => { e.preventDefault(); setDone(false); const form = e.currentTarget; const password = new FormData(form).get("password"); void run(async () => { await call("PUT", "/account/password", { password }); form.reset(); setDone(true); await reload(); }); }}>
        <label>Nouveau mot de passe<input name="password" type="password" required minLength={10} maxLength={200} autoComplete="new-password" /></label><button disabled={busy}>Changer</button></form>
      <p className="muted" role="status">{done ? "Mot de passe changé. Vos autres sessions sont fermées." : "10 caractères au moins. Vos autres sessions seront fermées."}</p><ErrorText error={error} />
    </Section>
  );
}

function Profile({ account, reload }: { account: Account; reload: () => Promise<void> }) {
  const { busy, error, run } = useAction();
  return (
    <Section title="Profil">
      <form className="inline" onSubmit={(e) => { e.preventDefault(); const name = new FormData(e.currentTarget).get("name"); void run(async () => { await call("PUT", "/account/name", { name }); await reload(); }); }}>
        <label>Nom<input name="name" required maxLength={80} defaultValue={account.name} autoComplete="name" /></label><button disabled={busy}>Enregistrer</button></form>
      <p className="muted">{account.email}. {account.groups.length ? `Groupes : ${account.groups.join(", ")}. ` : ""}L'administration peut changer l'adresse et les groupes.</p><ErrorText error={error} />
    </Section>
  );
}

export function SessionsPage({ changed }: { changed: () => Promise<void> }) {
  const account = useData<Account>("/account"), events = useData<Event[]>("/account/events");
  const { busy, error, run } = useAction();
  useTitle("Sessions et activité");
  return (
    <>
      <h1>Sessions et activité</h1>
      <Section title="Où vous êtes connecté"><Loaded from={account}>{(a) => <ul className="rows">{a.sessions.map((s) => <li key={s.id}><div><p className="strong">{device(s.agent)}{s.current && <span className="tag">Cette session</span>}</p><p className="muted">{s.ip}, active le {moment(s.seenAt)}</p></div>
        {!s.current && <button disabled={busy} aria-label={`Fermer la session ${device(s.agent)}`} onClick={() => void run(async () => { await call("DELETE", `/account/sessions/${s.id}`); await Promise.all([account.reload(), events.reload(), changed()]); })}>Fermer</button>}</li>)}</ul>}</Loaded><ErrorText error={error} /></Section>
      <Section title="Activité récente"><p className="muted">Une ligne que vous ne reconnaissez pas ? Changez votre mot de passe.</p><Loaded from={events}>{(all) => <EventList events={all} />}</Loaded></Section>
    </>
  );
}

const BAD = new Set(["LOGIN_FAILED", "TOKEN_REPLAYED"]);
export function EventList({ events, people }: { events: Event[]; people?: boolean }) {
  return events.length === 0 ? <p>Rien pour l'instant.</p> : <ol className="events">{events.map((e) => <li key={e.id}><time dateTime={new Date(e.at).toISOString()}>{moment(e.at)}</time><div><p className={BAD.has(e.kind) ? "bad" : undefined}>{describe(e)}</p>{(people || e.agent) && <p className="muted">{[people && e.person, e.actor && `par ${e.actor}`, e.agent && !e.actor && device(e.agent), e.ip].filter(Boolean).join(", ")}</p>}</div></li>)}</ol>;
}

interface Application { id: string; name: string; usedAt: number | null; scopes: string[]; offline: boolean }
export function ApplicationsPage() {
  const list = useData<Application[]>("/account/applications");
  const { busy, error, run } = useAction();
  useTitle("Applications");
  return (
    <>
      <h1>Applications</h1><p>Celles où vous êtes entré avec ce compte, et ce qu'elles voient de vous.</p><ErrorText error={error} />
      <Loaded from={list}>{(all) => all.length === 0 ? <p>Aucune pour l'instant.</p> : <ul className="rows">{all.map((a) => <li key={a.id}><div><h2>{a.name}</h2><p>{a.scopes.filter((s) => s !== "openid").map((s) => SCOPES[s]).join(". ") || SCOPES.openid}.</p>{a.usedAt && <p className="muted">Dernier accès le {moment(a.usedAt)}</p>}</div>
        <button disabled={busy} aria-label={`Retirer l'accès de ${a.name}`} onClick={() => { if (confirm(`Retirer l'accès de ${a.name} ?`)) void run(async () => { await call("DELETE", `/account/applications/${a.id}`); await list.reload(); }); }}>Retirer l'accès</button></li>)}</ul>}</Loaded>
    </>
  );
}
