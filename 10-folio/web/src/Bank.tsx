import { useState } from "react";
import { Money } from "./common";
import { GuidedForm } from "./EntryForm";
import { call, Day, ErrorText, go, Loaded, longDay, plural, useAction, useData, useLocation, useTitle } from "./lib";
import type { BankState, Context, LedgerLine, Waiting } from "./types";

export function BankPage({ book, year, canEdit, reload }: Context) {
  const { searchParams } = useLocation();
  const banks = book.accounts.filter((a) => a.number.startsWith("51"));
  const number = searchParams.get("compte") ?? banks[0]?.number ?? "512";
  const url = `/books/${book.id}/bank/${number}`;
  const state = useData<BankState>(url);
  const [open, setOpen] = useState<{ id: number; mode: "record" | "choose" }>();
  const [message, setMessage] = useState<string>();
  const { busy, error, run } = useAction();
  useTitle(`Banque, ${book.name}`);
  const act = (work: () => Promise<string | void>) => { setMessage(undefined); return run(async () => { setMessage((await work()) || undefined); setOpen(undefined); await Promise.all([state.reload(), reload()]); }); };
  return (
    <>
      <div className="line"><h2>Rapprochement bancaire</h2><div className="row">
        {banks.length > 1 && <select aria-label="Compte de banque" value={number} onChange={(e) => go(`/b/${book.id}/banque?annee=${year.id}&compte=${e.target.value}`)}>{banks.map((b) => <option key={b.id} value={b.number}>{b.number} {b.name}</option>)}</select>}
        {canEdit && <label className="button primary file">Importer un relevé<input type="file" disabled={busy} accept=".ofx,.qfx,.csv,.xml,.txt" onChange={(e) => { const file = e.target.files![0]; e.target.value = ""; if (file) void act(async () => { const r = await call<{ added: number; known: number }>("POST", `${url}/statements`, new Blob([file])); return `${plural(r.added, "opération ajoutée", "opérations ajoutées")}${r.known ? `, ${r.known} déjà ${r.known > 1 ? "connues" : "connue"}` : ""}.`; }); }} /></label>}
      </div></div>
      {message && <p role="status" className="done">{message}</p>}
      <ErrorText error={error} />
      <Loaded from={state}>{(s) => (
        <>
          <Balance state={s} />
          {year.drafts > 0 && s.waitingTotal > 0 && <p className="note">{plural(year.drafts, "brouillon")} {year.drafts > 1 ? "ne sont pas comptés" : "n'est pas compté"} ici. <a href={`/b/${book.id}/ecritures?annee=${year.id}`}>Validez-{year.drafts > 1 ? "les" : "le"} d'abord</a> pour ne pas enregistrer deux fois la même opération.</p>}
          <section>
            <div className="line"><h3>{s.waitingTotal === 0 ? "Tout le relevé est rapproché" : `${plural(s.waitingTotal, "opération")} du relevé à traiter`}</h3>
              {canEdit && s.sure > 0 && <button className="primary" disabled={busy} onClick={() => void act(async () => `${plural((await call<{ matched: number }>("POST", `${url}/sure`)).matched, "opération rapprochée", "opérations rapprochées")}.`)}>{s.sure > 1 ? `Rapprocher les ${s.sure} certaines` : "Rapprocher celle qui est certaine"}</button>}</div>
            {s.waitingTotal === 0 && s.matched.length === 0 && <p className="empty">Téléchargez un relevé sur le site de votre banque (OFX, CAMT.053 ou CSV), puis importez-le ici.</p>}
            <ul className="rows">{s.waiting.map((w) => (
              <li key={w.line.id}>
                <div className="line"><div><span className="strong">{w.line.label}</span><p className="meta"><Day day={w.line.day} /></p></div><strong><Money cents={w.line.amount} sign /></strong></div>
                {w.proposal.length > 0 && <div className="match"><LedgerLines lines={w.proposal} book={book.id} />{canEdit && <button disabled={busy} aria-label={`Rapprocher ${w.line.label}`} onClick={() => void act(() => call("PUT", `${url}/lines/${w.line.id}/match`, { ids: w.proposal.map((l) => l.id) }))}>Rapprocher</button>}</div>}
                {canEdit && open?.id !== w.line.id && <div className="row">
                  {w.proposal.length === 0 && <button aria-label={`Enregistrer ${w.line.label}`} onClick={() => setOpen({ id: w.line.id, mode: "record" })}>Enregistrer l'écriture</button>}
                  {s.missing.length > 0 && <button className="link" aria-label={`Choisir les écritures de ${w.line.label}`} onClick={() => setOpen({ id: w.line.id, mode: "choose" })}>Choisir parmi les écritures</button>}
                </div>}
                {open?.id === w.line.id && open.mode === "record" && <div className="panel"><GuidedForm book={book} year={year} bank={w.line} bankAccount={number} suggested={w.account} cancel={() => setOpen(undefined)} save={async (d) => { await call("POST", `${url}/lines/${w.line.id}/entry`, d); setOpen(undefined); await Promise.all([state.reload(), reload()]); }} /></div>}
                {open?.id === w.line.id && open.mode === "choose" && <Choose waiting={w} missing={s.missing} busy={busy} cancel={() => setOpen(undefined)} choose={(ids) => void act(() => call("PUT", `${url}/lines/${w.line.id}/match`, { ids }))} />}
              </li>
            ))}</ul>
            {s.waitingTotal > s.waiting.length && <p className="muted">Les {s.waiting.length} plus anciennes sont affichées.</p>}
          </section>
          {s.missingTotal > 0 && <section><h3>{plural(s.missingTotal, "écriture")} absente{s.missingTotal > 1 && "s"} du relevé</h3><p className="muted">Chèque pas encore débité, virement en route, ou erreur de saisie.</p><LedgerLines lines={s.missing} book={book.id} /></section>}
          {s.matched.length > 0 && <section><details><summary>Dernières opérations rapprochées</summary><ul className="rows">{s.matched.map((m) => (
            <li key={m.line.id}><div className="line"><div><span className="strong">{m.line.label}</span><p className="meta"><Day day={m.line.day} /> · {m.entries.map((e) => e.label).join(", ")}</p></div><div className="row"><Money cents={m.line.amount} sign />{canEdit && <button className="link" disabled={busy} aria-label={`Séparer ${m.line.label}`} onClick={() => void act(() => call("DELETE", `${url}/lines/${m.line.id}/match`))}>Séparer</button>}</div></div></li>
          ))}</ul></details></section>}
        </>
      )}</Loaded>
    </>
  );
}

function Balance({ state: s }: { state: BankState }) {
  const gap = s.announced === null ? null : s.announced - s.expected;
  return (
    <div className="equation">
      <dl>
        <div><dt>Solde en comptabilité</dt><dd><Money cents={s.ledger} /></dd></div>
        <div><dt>Écritures absentes du relevé</dt><dd><Money cents={-s.onlyLedger} sign /></dd></div>
        <div><dt>Opérations à enregistrer</dt><dd><Money cents={s.onlyBank} sign /></dd></div>
        <div className="total"><dt>Solde attendu à la banque</dt><dd><Money cents={s.expected} /></dd></div>
      </dl>
      {gap !== null && <p className={gap === 0 ? "done" : "note"}>{gap === 0 ? `C'est le solde annoncé par la banque au ${longDay(s.announcedDay!)}.` : <>La banque annonce <Money cents={s.announced!} /> au {longDay(s.announcedDay!)}, soit un écart de <Money cents={gap} sign />. Il manque sans doute un relevé, ou le solde de départ.</>}</p>}
    </div>
  );
}

const LedgerLines = ({ lines, book }: { lines: LedgerLine[]; book: number }) => <ul className="ledger-lines">{lines.map((l) => <li key={l.id}><span><Day day={l.day} /> <a href={`/b/${book}/ecritures/${l.entryId}`}>{l.label}</a></span><Money cents={l.amount} sign /></li>)}</ul>;

function Choose({ waiting: w, missing, busy, choose, cancel }: { waiting: Waiting; missing: LedgerLine[]; busy: boolean; choose: (ids: number[]) => void; cancel: () => void }) {
  const [ids, setIds] = useState<number[]>([]);
  const left = w.line.amount - missing.filter((l) => ids.includes(l.id)).reduce((s, l) => s + l.amount, 0);
  return (
    <div className="panel">
      <ul className="ledger-lines choose">{missing.map((l) => <li key={l.id}><label><input type="checkbox" checked={ids.includes(l.id)} onChange={() => setIds((all) => all.includes(l.id) ? all.filter((i) => i !== l.id) : [...all, l.id])} /><span><Day day={l.day} /> {l.label}</span><Money cents={l.amount} sign /></label></li>)}</ul>
      <div className="line"><p role="status">{left === 0 ? "Le compte est bon." : <>Reste à trouver <Money cents={left} sign /></>}</p><div className="row"><button className="primary" disabled={busy || ids.length === 0 || left !== 0} onClick={() => choose(ids)}>Rapprocher</button><button onClick={cancel}>Fermer</button></div></div>
    </div>
  );
}
