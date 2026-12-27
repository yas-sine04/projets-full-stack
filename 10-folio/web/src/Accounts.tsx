import { type FormEvent, useMemo, useState } from "react";
import { Money } from "./common";
import { call, Day, ErrorText, Loaded, plural, useAction, useData, useTitle } from "./lib";
import type { Context, LedgerDetail, Total } from "./types";

export function AccountsPage({ book, year, canEdit, reload }: Context) {
  const reports = useData<{ totals: Total[] }>(`/books/${book.id}/years/${year.id}/reports`);
  const [filter, setFilter] = useState("");
  const { busy, error, run } = useAction();
  useTitle(`Comptes, ${book.name}`);
  const wanted = (a: { number: string; name: string }) => a.number.startsWith(filter.trim()) || a.name.toLowerCase().includes(filter.trim().toLowerCase());
  return (
    <>
      <div className="line"><h2>Comptes mouvementés</h2><input type="search" aria-label="Filtrer les comptes" placeholder="Numéro ou nom" value={filter} onChange={(e) => setFilter(e.target.value)} /></div>
      <Loaded from={reports}>{({ totals }) => {
        const used = totals.filter(wanted);
        const rest = book.accounts.filter((a) => wanted(a) && !totals.some((t) => t.number === a.number));
        const debit = used.reduce((s, t) => s + t.debit, 0), credit = used.reduce((s, t) => s + t.credit, 0);
        return (
          <>
            {used.length === 0 ? <p className="empty">Aucun mouvement validé{filter && " sur ces comptes"}.</p> : (
              <div className="scroll"><table className="sheet"><thead><tr><th scope="col">Compte</th><th scope="col" className="num">Débit</th><th scope="col" className="num">Crédit</th><th scope="col" className="num">Solde</th></tr></thead>
                <tbody>{used.map((t) => <tr key={t.id}><td><a href={`/b/${book.id}/comptes/${t.number}?annee=${year.id}`}><b>{t.number}</b> {t.name}</a></td><td><Money cents={t.debit} /></td><td><Money cents={t.credit} /></td><td><Money cents={t.debit - t.credit} /></td></tr>)}</tbody>
                <tfoot><tr><th scope="row">Total</th><td><Money cents={debit} /></td><td><Money cents={credit} /></td><td><Money cents={debit - credit} /></td></tr></tfoot></table></div>
            )}
            {rest.length > 0 && <details><summary>{plural(rest.length, "compte")} sans mouvement</summary><ul className="columns">{rest.map((a) => <li key={a.id}><b>{a.number}</b> {a.name}</li>)}</ul></details>}
          </>
        );
      }}</Loaded>
      {canEdit && <section><h2>Ajouter un compte</h2><form className="row" onSubmit={(e: FormEvent<HTMLFormElement>) => { e.preventDefault(); const element = e.currentTarget; const body = Object.fromEntries(new FormData(element)); void run(async () => { await call("POST", `/books/${book.id}/accounts`, body); element.reset(); await reload(); }); }}>
        <label>Numéro<input name="number" required inputMode="numeric" pattern="[1-7][0-9]{2,9}" title="3 à 10 chiffres, commençant par 1 à 7" autoComplete="off" /></label><label>Nom<input name="name" required maxLength={100} autoComplete="off" /></label><button disabled={busy}>Ajouter</button></form><ErrorText error={error} /></section>}
    </>
  );
}

export function LedgerPage({ book, year, canEdit, number }: Context & { number: string }) {
  const url = `/books/${book.id}/years/${year.id}/ledger/${number}`;
  const detail = useData<LedgerDetail>(url);
  const [all, setAll] = useState(false);
  const [chosen, setChosen] = useState<Set<number>>(new Set());
  const { busy, error, run } = useAction();
  useTitle(`Compte ${number}, ${book.name}`);
  const gap = useMemo(() => detail.data?.rows.filter((r) => chosen.has(r.id)).reduce((s, r) => s + r.debit - r.credit, 0) ?? 0, [detail.data, chosen]);
  const letters = number.startsWith("4") && canEdit && !year.closedAt;
  const letter = (groups: number[][]) => run(async () => { await call("POST", `${url}/letters`, { groups }); setChosen(new Set()); await detail.reload(); });
  const toggle = (id: number) => setChosen((all) => { const next = new Set(all); if (!next.delete(id)) next.add(id); return next; });
  return <Loaded from={detail}>{(d) => {
    // Les plus récentes, et tout ce qui reste à lettrer.
    const rows = all ? d.rows : d.rows.filter((r, i) => i >= d.rows.length - 500 || (letters && !r.letter));
    return (
    <>
      <p><a href={`/b/${book.id}/comptes?annee=${year.id}`}>Tous les comptes</a></p>
      <div className="line"><h2>{d.number} {d.name}</h2><p>Solde <strong><Money cents={d.debit - d.credit} /></strong></p></div>
      {letters && d.rows.length > 0 && <div className="note line"><p>{chosen.size > 0 ? <span role="status">{plural(chosen.size, "ligne choisie", "lignes choisies")}, {gap === 0 ? "qui se compensent" : <>écart de <Money cents={Math.abs(gap)} /></>}</span> : d.suggestions.length > 0 ? `${plural(d.suggestions.length, "groupe")} de factures et règlements qui se compensent.` : "Cochez une facture et ses règlements pour les lettrer ensemble."}</p>
        {chosen.size > 0 ? <div className="row"><button className="primary" disabled={busy || chosen.size < 2 || gap !== 0} onClick={() => void letter([[...chosen]])}>Lettrer</button><button onClick={() => setChosen(new Set())}>Tout décocher</button></div> : d.suggestions.length > 0 && <button className="primary" disabled={busy} onClick={() => void letter(d.suggestions)}>Lettrer ces groupes</button>}</div>}
      <ErrorText error={error} />
      {rows.length < d.rows.length && <div className="line"><p className="muted">{plural(d.rows.length - rows.length, "ligne ancienne masquée", "lignes anciennes masquées")}.</p><button onClick={() => setAll(true)}>Tout afficher</button></div>}
      {d.rows.length === 0 ? <p className="empty">Aucun mouvement dans cet exercice.</p> : (
        <div className="scroll"><table className="sheet"><thead><tr>{letters && <th scope="col"><span className="hidden">Choisir</span></th>}<th scope="col">Date</th><th scope="col">Libellé</th><th scope="col" className="num">Débit</th><th scope="col" className="num">Crédit</th><th scope="col" className="num">Solde</th>{number.startsWith("4") && <th scope="col">Lettre</th>}</tr></thead>
          <tbody>{rows.map((r) => (
            <tr key={r.id} className={chosen.has(r.id) ? "chosen" : undefined}>
              {letters && <td>{!r.letter && <input type="checkbox" aria-label={`${r.label}, ${r.debit ? "débit" : "crédit"}`} checked={chosen.has(r.id)} onChange={() => toggle(r.id)} />}</td>}
              <td><Day day={r.day} /></td><td><a href={`/b/${book.id}/ecritures/${r.entryId}`}>{r.label}</a>{r.piece && <span className="muted"> {r.piece}</span>}</td>
              <td>{r.debit > 0 && <Money cents={r.debit} />}</td><td>{r.credit > 0 && <Money cents={r.credit} />}</td><td><Money cents={r.balance} /></td>
              {number.startsWith("4") && <td>{r.letter && (letters ? <button className="link" disabled={busy} title="Délettrer" aria-label={`Délettrer ${r.letter}`} onClick={() => void run(async () => { await call("DELETE", `${url}/letters/${r.letter}`); await detail.reload(); })}>{r.letter}</button> : r.letter)}</td>}
            </tr>
          ))}</tbody></table></div>
      )}
    </>
    );
  }}</Loaded>;
}
