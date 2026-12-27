import { type FormEvent, useRef, useState } from "react";
import { AccountInput, Money } from "./common";
import { guidedLines, journalFor, type Kind, RATES } from "./guide";
import { ErrorText, today, useAction } from "./lib";
import { parseAmount, toInput } from "./money";
import type { BankLine, Book, Draft, Entry, LineInput, Year } from "./types";

/** Date proposée : aujourd'hui, ou la fin de l'exercice s'il est passé. */
const defaultDay = (year: Year) => { const now = today(); return now < year.starts ? year.starts : now > year.ends ? year.ends : now; };

/**
 * Saisie guidée : la personne donne le total, le taux et la nature ; l'écriture s'en déduit, sous ses yeux.
 * bank : opération lue sur le relevé, dont le montant et le compte de banque sont alors imposés.
 */
export function GuidedForm({ book, year, bank, bankAccount, suggested, save, cancel }: { book: Book; year: Year; bank?: BankLine; bankAccount?: string; suggested?: string | null; save: (d: Draft) => Promise<unknown>; cancel?: () => void }) {
  const [kind, setKind] = useState<Kind>(bank && bank.amount > 0 ? "income" : "expense");
  const [account, setAccount] = useState(suggested ?? "");
  const [payment, setPayment] = useState(bankAccount ?? "512");
  const [total, setTotal] = useState(bank ? toInput(Math.abs(bank.amount)) : "");
  const [rate, setRate] = useState(bank ? 0 : 200);
  const key = useRef(crypto.randomUUID());
  const { busy, error, run } = useAction();
  const cents = parseAmount(total);
  const lines = cents ? guidedLines(kind, account.trim(), payment, cents, rate) : [];
  function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const form = new FormData(e.currentTarget);
    void run(async () => {
      if (!cents) throw new Error("Indiquez un montant, par exemple 1 234,50.");
      await save({ journal: journalFor(kind, payment), day: String(form.get("day")), piece: String(form.get("piece")), label: String(form.get("label")), lines, key: key.current });
    });
  }
  const payments = book.accounts.filter((a) => /^5[13]|^40|^41|^455|^108/.test(a.number));
  return (
    <form className="entry-form" onSubmit={submit}>
      {!bank && <fieldset className="switch"><legend className="hidden">Sens</legend>{(["expense", "income"] as const).map((k) => <label key={k}><input type="radio" name="kind" checked={kind === k} onChange={() => setKind(k)} />{k === "expense" ? "Dépense" : "Recette"}</label>)}</fieldset>}
      <div className="fields">
        <label>Date<input name="day" type="date" required defaultValue={bank?.day ?? defaultDay(year)} min={bank ? undefined : year.starts} max={bank ? undefined : year.ends} /></label>
        <label className="wide">Libellé<input name="label" required maxLength={200} defaultValue={bank?.label ?? ""} placeholder={kind === "expense" ? "Fournisseur, objet de l'achat" : "Client, objet de la vente"} autoComplete="off" /></label>
        <label>Pièce<input name="piece" maxLength={50} placeholder="N° de facture" autoComplete="off" /></label>
      </div>
      <div className="fields">
        {bank ? <p className="field">Montant<strong><Money cents={Math.abs(bank.amount)} /></strong></p> : <label>Total payé, TVA comprise<input inputMode="decimal" value={total} onChange={(e) => setTotal(e.target.value)} required autoComplete="off" placeholder="0,00" /></label>}
        <label>TVA<select value={rate} onChange={(e) => setRate(Number(e.target.value))}>{RATES.map((r) => <option key={r} value={r}>{r === 0 ? "Sans TVA" : `${r / 10} %`.replace(".", ",")}</option>)}</select></label>
        <AccountInput book={book} label={kind === "expense" ? "Nature de la dépense" : "Nature de la recette"} value={account} onChange={setAccount} filter={(a) => kind === "expense" ? /^[62]/.test(a.number) || bank !== undefined : /^7/.test(a.number) || bank !== undefined} />
        {!bank && <label>{kind === "expense" ? "Payé avec" : "Reçu sur"}<select value={payment} onChange={(e) => setPayment(e.target.value)}>{payments.map((a) => <option key={a.id} value={a.number}>{a.number.startsWith("40") || a.number.startsWith("41") ? `Pas encore : ${a.name}` : a.name}</option>)}</select></label>}
      </div>
      {lines.length > 0 && account.trim() !== "" && <Preview book={book} lines={lines} />}
      <ErrorText error={error} />
      <div className="row"><button className="primary" disabled={busy}>{bank ? "Enregistrer et rapprocher" : "Enregistrer le brouillon"}</button>{cancel && <button type="button" onClick={cancel}>Fermer</button>}</div>
    </form>
  );
}

function Preview({ book, lines }: { book: Book; lines: LineInput[] }) {
  return <table className="lines"><caption>Écriture correspondante</caption><thead><tr><th scope="col">Compte</th><th scope="col">Débit</th><th scope="col">Crédit</th></tr></thead><tbody>{lines.map((l, i) => <tr key={i}><td><b>{l.account}</b> {book.accounts.find((a) => a.number === l.account)?.name}</td><td>{l.debit > 0 && <Money cents={l.debit} />}</td><td>{l.credit > 0 && <Money cents={l.credit} />}</td></tr>)}</tbody></table>;
}

interface Edited { key: number; account: string; label: string; debit: string; credit: string }
const amountOf = (text: string) => (text.trim() === "" ? 0 : parseAmount(text));

/** Saisie libre, ligne par ligne. */
export function FullForm({ book, year, entry, save, cancel }: { book: Book; year: Year; entry?: Entry; save: (d: Draft) => Promise<unknown>; cancel?: () => void }) {
  const next = useRef(0);
  const blank = (): Edited => ({ key: next.current++, account: "", label: "", debit: "", credit: "" });
  const [lines, setLines] = useState<Edited[]>(() => entry ? entry.lines.map((l) => ({ key: next.current++, account: l.account, label: l.label, debit: l.debit ? toInput(l.debit) : "", credit: l.credit ? toInput(l.credit) : "" })) : [blank(), blank()]);
  const key = useRef(crypto.randomUUID());
  const { busy, error, run } = useAction();
  const debit = lines.reduce((sum, l) => sum + (amountOf(l.debit) ?? 0), 0);
  const credit = lines.reduce((sum, l) => sum + (amountOf(l.credit) ?? 0), 0);
  const change = (k: number, values: Partial<Edited>) => setLines((all) => all.map((l) => (l.key === k ? { ...l, ...values } : l)));
  /** En arrivant sur une ligne vide, propose le montant qui équilibre l'écriture. */
  const fill = (l: Edited, side: "debit" | "credit") => {
    const gap = side === "debit" ? credit - debit : debit - credit;
    if (!l.debit && !l.credit && gap > 0) change(l.key, { [side]: toInput(gap) });
  };
  function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const form = new FormData(e.currentTarget);
    void run(async () => {
      const used = lines.filter((l) => l.account || l.debit || l.credit);
      const parsed = used.map((l, i) => {
        const d = amountOf(l.debit), c = amountOf(l.credit);
        if (d === null || c === null) throw new Error(`Ligne ${i + 1} : montant illisible. Écrivez par exemple 1 234,50.`);
        return { account: l.account.trim(), label: l.label, debit: d, credit: c };
      });
      await save({ journal: String(form.get("journal")), day: String(form.get("day")), piece: String(form.get("piece")), label: String(form.get("label")), lines: parsed, version: entry?.version, key: entry ? undefined : key.current });
    });
  }
  return (
    <form className="entry-form" onSubmit={submit}>
      <div className="fields">
        <label>Date<input name="day" type="date" required defaultValue={entry?.day ?? defaultDay(year)} /></label>
        <label className="wide">Libellé<input name="label" required maxLength={200} defaultValue={entry?.label} autoComplete="off" /></label>
        <label>Pièce<input name="piece" maxLength={50} defaultValue={entry?.piece} autoComplete="off" /></label>
        <label>Journal<select name="journal" defaultValue={entry?.journal ?? "OD"}>{book.journals.map((j) => <option key={j.code} value={j.code}>{j.name}</option>)}</select></label>
      </div>
      <ol className="grid-lines">{lines.map((l, i) => (
        <li key={l.key}>
          <AccountInput book={book} label={`Compte, ligne ${i + 1}`} hideLabel value={l.account} onChange={(account) => change(l.key, { account })} />
          <input aria-label={`Libellé, ligne ${i + 1}`} placeholder="Libellé (facultatif)" value={l.label} maxLength={200} onChange={(e) => change(l.key, { label: e.target.value })} />
          <input aria-label={`Débit, ligne ${i + 1}`} placeholder="Débit" inputMode="decimal" className="amount" value={l.debit} onFocus={() => fill(l, "debit")} onChange={(e) => change(l.key, { debit: e.target.value, credit: "" })} />
          <input aria-label={`Crédit, ligne ${i + 1}`} placeholder="Crédit" inputMode="decimal" className="amount" value={l.credit} onFocus={() => fill(l, "credit")} onChange={(e) => change(l.key, { credit: e.target.value, debit: "" })} />
          <button type="button" className="link" disabled={lines.length <= 2} aria-label={`Retirer la ligne ${i + 1}`} onClick={() => setLines((all) => all.filter((x) => x.key !== l.key))}>Retirer</button>
        </li>
      ))}</ol>
      <div className="line"><button type="button" onClick={() => setLines((all) => [...all, blank()])}>Ajouter une ligne</button>
        <p role="status" className={debit === credit ? "muted" : "error"}>Débit <Money cents={debit} />, crédit <Money cents={credit} />{debit === credit ? debit > 0 && " : équilibrée" : <> : écart de <Money cents={Math.abs(debit - credit)} /></>}</p></div>
      <ErrorText error={error} />
      <div className="row"><button className="primary" disabled={busy}>Enregistrer le brouillon</button>{cancel && <button type="button" onClick={cancel}>{entry ? "Abandonner" : "Fermer"}</button>}</div>
    </form>
  );
}
