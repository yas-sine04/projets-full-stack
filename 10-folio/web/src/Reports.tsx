import { useState } from "react";
import { Money } from "./common";
import { call, ErrorText, go, Loaded, longDay, plural, useAction, useData, useTitle } from "./lib";
import type { Book, Context, Report, Section } from "./types";

export function ReportsPage({ book, year, reload }: Context) {
  const [drafts, setDrafts] = useState(false);
  const reports = useData<{ report: Report }>(`/books/${book.id}/years/${year.id}/reports${drafts ? "?drafts=true" : ""}`);
  useTitle(`États, ${book.name}`);
  return (
    <>
      {year.drafts > 0 && <label className="check"><input type="checkbox" checked={drafts} onChange={(e) => setDrafts(e.target.checked)} />Compter aussi {year.drafts > 1 ? `les ${year.drafts} brouillons` : "le brouillon"}</label>}
      <Loaded from={reports}>{({ report: r }) => (
        <>
          <section className="statement"><div className="line"><h2>Compte de résultat</h2><p className="headline">{r.result >= 0 ? "Bénéfice" : "Perte"} <strong><Money cents={r.result} /></strong></p></div>
            <div className="sides"><Side title="Produits" sections={r.income} total={r.incomeTotal} /><Side title="Charges" sections={r.expenses} total={r.expenseTotal} /></div></section>
          <section className="statement"><h2>Bilan au {longDay(year.ends)}</h2>
            <div className="sides"><Side title="Actif" sections={r.assets} total={r.balanceTotal} /><Side title="Passif" sections={r.liabilities} total={r.balanceTotal} /></div></section>
        </>
      )}</Loaded>
      <Check key={year.id} book={book} year={year.id} />
      {book.role === "OWNER" && !year.closedAt && <Close book={book} year={year} reload={reload} />}
    </>
  );
}

const Side = ({ title, sections, total }: { title: string; sections: Section[]; total: number }) => (
  <table className="side"><caption>{title}</caption>{sections.map((s) => (
    <tbody key={s.name}><tr className="group"><th scope="rowgroup">{s.name}</th><td><Money cents={s.total} /></td></tr>{s.items.map((i) => <tr key={i.number + i.name}><td><b>{i.number}</b> {i.name}</td><td><Money cents={i.amount} /></td></tr>)}</tbody>
  ))}<tfoot><tr><th scope="row">Total</th><td><Money cents={total} /></td></tr></tfoot></table>
);

function Check({ book, year }: { book: Book; year: number }) {
  const [result, setResult] = useState<{ checked: number; broken: number | null; fingerprint: string | null }>();
  const { busy, error, run } = useAction();
  return (
    <section><h2>Contrôle et export</h2>
      <p>Chaque écriture validée porte une empreinte qui dépend de toutes les précédentes. Le contrôle les recalcule : une modification faite en douce, même dans la base, se verrait.</p>
      <div className="row"><button disabled={busy} onClick={() => void run(async () => setResult(await call("GET", `/books/${book.id}/years/${year}/check`)))}>Contrôler les écritures</button>
        {book.siren ? <a className="button" href={`/api/books/${book.id}/years/${year}/fec`} download>Télécharger le FEC</a> : <span className="muted">Pour l'export FEC, <a href={`/b/${book.id}/reglages?annee=${year}`}>indiquez le SIREN</a>.</span>}</div>
      <ErrorText error={error} />
      {result && (result.broken === null ? <div className="done" role="status">{result.checked === 0 ? "Aucune écriture validée pour l'instant." : <>{plural(result.checked, "écriture intacte", "écritures intactes")}. Empreinte à noter hors du logiciel pour comparer plus tard :<br /><code>{result.fingerprint}</code></>}</div> : <p role="alert" className="error">L'écriture n° {result.broken} a été modifiée ou retirée hors du logiciel. Les {result.checked} précédentes sont intactes.</p>)}
    </section>
  );
}

function Close({ book, year, reload }: { book: Book; year: Context["year"]; reload: () => Promise<void> }) {
  const { busy, error, run } = useAction();
  return (
    <section><h2>Clôturer l'exercice</h2>
      <p>Les soldes du bilan et le résultat sont reportés au {longDay(new Date(Date.parse(year.ends) + 86_400_000).toISOString())}, et l'exercice ne peut plus changer. C'est définitif.</p>
      <div><button className="danger" disabled={busy} onClick={() => { if (confirm("Clôturer définitivement cet exercice ?")) void run(async () => { await call("POST", `/books/${book.id}/years/${year.id}/close`); await reload(); go(`/b/${book.id}/etats?annee=${year.id}`); }); }}>Clôturer</button></div>
      <ErrorText error={error} />
    </section>
  );
}
