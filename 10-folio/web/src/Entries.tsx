import { type FormEvent, useState } from "react";
import { Money } from "./common";
import { FullForm, GuidedForm } from "./EntryForm";
import { call, Day, ErrorText, go, Loaded, longDay, plural, query, today, useAction, useData, useLocation, useTitle } from "./lib";
import type { Context, Draft, Entry } from "./types";

interface Page { items: Entry[]; total: number }

export function EntriesPage({ book, year, canEdit, reload }: Context) {
  const { searchParams } = useLocation();
  const q = searchParams.get("q") ?? "";
  const journal = searchParams.get("journal") ?? "";
  const page = Number(searchParams.get("page") ?? 1);
  const base = `/books/${book.id}/years/${year.id}`;
  const drafts = useData<Page>(`${base}/entries?status=DRAFT`);
  const posted = useData<Page>(`${base}/entries${query({ status: "POSTED", q, journal, page })}`);
  const [form, setForm] = useState<"guided" | "full">();
  const [saved, setSaved] = useState<string>();
  const [count, setCount] = useState(0);
  const { busy, error, run } = useAction();
  useTitle(`Écritures, ${book.name}`);
  const open = canEdit && !year.closedAt;
  const link = (values: Record<string, string | number>) => `/b/${book.id}/ecritures${query({ annee: year.id, q, journal, ...values })}`;
  const refresh = () => Promise.all([drafts.reload(), posted.reload(), reload()]);
  async function save(draft: Draft) {
    await call("POST", `/books/${book.id}/entries`, draft);
    setSaved(draft.label);
    setCount((c) => c + 1);
    await refresh();
  }
  const props = { book, year, save, cancel: () => { setForm(undefined); setSaved(undefined); } };
  return (
    <>
      {open && !form && <div className="row"><button className="primary" onClick={() => setForm("guided")}>Saisir une dépense ou une recette</button><button onClick={() => setForm("full")}>Saisir une écriture complète</button></div>}
      {open && form && (
        <section className="panel"><h2>{form === "guided" ? "Dépense ou recette" : "Écriture complète"}</h2>
          {saved && <p role="status" className="done">Brouillon enregistré : {saved}</p>}
          {form === "guided" ? <GuidedForm key={count} {...props} /> : <FullForm key={count} {...props} />}
        </section>
      )}
      {drafts.data && drafts.data.total > 0 && (
        <section>
          <div className="line"><h2>{plural(drafts.data.total, "brouillon")} à valider</h2>
            {open && <button className="primary" disabled={busy} onClick={() => void run(async () => { await call("POST", `${base}/post`, { ids: drafts.data!.items.map((e) => e.id) }); await refresh(); })}>{drafts.data.total > drafts.data.items.length ? `Valider les ${drafts.data.items.length} premiers` : drafts.data.total > 1 ? "Tout valider" : "Valider"}</button>}</div>
          <p className="muted">Un brouillon se corrige librement. Une fois validé, il reçoit son numéro et ne change plus.</p>
          <ErrorText error={error} />
          <EntryList entries={drafts.data.items} book={book.id} />
        </section>
      )}
      <section>
        <div className="line"><h2>Écritures validées</h2>
          <form role="search" className="row" onSubmit={(e: FormEvent<HTMLFormElement>) => { e.preventDefault(); go(link({ q: String(new FormData(e.currentTarget).get("q")), page: "" })); }}>
            <input key={q} type="search" name="q" defaultValue={q} aria-label="Chercher une écriture" placeholder="Libellé, pièce, montant, compte" />
            <select aria-label="Journal" value={journal} onChange={(e) => go(link({ journal: e.target.value, page: "" }))}><option value="">Tous les journaux</option>{book.journals.map((j) => <option key={j.code} value={j.code}>{j.name}</option>)}</select>
            <button>Chercher</button>
          </form></div>
        <Loaded from={posted}>{(p) => p.total === 0 ? <p className="empty">{q || journal ? <>Aucune écriture ne correspond. <a href={`/b/${book.id}/ecritures?annee=${year.id}`}>Tout afficher</a></> : "Aucune écriture validée dans cet exercice."}</p> : (
          <>
            <EntryList entries={p.items} book={book.id} />
            {p.total > 50 && <nav className="line" aria-label="Pages">{page > 1 ? <a className="button" href={link({ page: page - 1 })}>Plus récentes</a> : <span />}<span>{plural(p.total, "écriture")}</span>{page * 50 < p.total ? <a className="button" href={link({ page: page + 1 })}>Plus anciennes</a> : <span />}</nav>}
          </>
        )}</Loaded>
      </section>
    </>
  );
}

const EntryList = ({ entries, book }: { entries: Entry[]; book: number }) => (
  <ul className="entries">{entries.map((e) => (
    <li key={e.id} className={e.reversedBy || e.reverses ? "cancelled" : undefined}>
      <div className="head"><span className="folio">{e.number ?? "–"}</span><div><a href={`/b/${book}/ecritures/${e.id}`}>{e.label}</a><p className="meta"><Day day={e.day} /> · {e.journal}{e.piece && ` · ${e.piece}`}{e.reversedBy && " · annulée"}</p></div></div>
      <Lines entry={e} />
    </li>
  ))}</ul>
);

const Lines = ({ entry }: { entry: Entry }) => (
  <table className="lines"><thead className="hidden"><tr><th scope="col">Compte</th><th scope="col">Débit</th><th scope="col">Crédit</th></tr></thead><tbody>{entry.lines.map((l) => (
    <tr key={l.id}><td><b>{l.account}</b> {l.label || l.accountName}</td><td>{l.debit > 0 && <Money cents={l.debit} />}</td><td>{l.credit > 0 && <Money cents={l.credit} />}</td></tr>
  ))}</tbody></table>
);

export function EntryPage({ book, id, canEdit, reload }: Context & { id: number }) {
  const entry = useData<Entry>(`/books/${book.id}/entries/${id}`);
  const [mode, setMode] = useState<"edit" | "reverse">();
  const { busy, error, run } = useAction();
  useTitle(entry.data?.label ?? "Écriture");
  const url = `/books/${book.id}/entries/${id}`;
  return <Loaded from={entry}>{(e) => {
    const year = book.years.find((y) => y.id === e.yearId)!;
    const back = `/b/${book.id}/ecritures?annee=${e.yearId}`;
    const open = canEdit && !year.closedAt;
    if (mode === "edit") return <section className="panel"><h2>Modifier le brouillon</h2><FullForm book={book} year={year} entry={e} cancel={() => setMode(undefined)} save={async (d) => { await call("PUT", url, d); await Promise.all([entry.reload(), reload()]); setMode(undefined); }} /></section>;
    return (
      <section className="single">
        <p><a href={back}>Toutes les écritures</a></p>
        <h2>{e.label}</h2>
        <dl className="facts">
          <div><dt>Numéro</dt><dd>{e.number ?? "Brouillon"}</dd></div><div><dt>Date</dt><dd>{longDay(e.day)}</dd></div><div><dt>Journal</dt><dd>{book.journals.find((j) => j.code === e.journal)?.name}</dd></div>
          {e.piece && <div><dt>Pièce</dt><dd>{e.piece}</dd></div>}{e.postedAt && <div><dt>Validée le</dt><dd>{longDay(e.postedAt)}</dd></div>}
        </dl>
        {e.reversedBy && <p className="note">Annulée par une <a href={`/b/${book.id}/ecritures/${e.reversedBy}`}>écriture inverse</a>.</p>}
        {e.reverses && <p className="note">Annule <a href={`/b/${book.id}/ecritures/${e.reverses}`}>l'écriture d'origine</a>.</p>}
        <Lines entry={e} />
        {e.status === "DRAFT" && open && <div className="row">
          <button className="primary" disabled={busy} onClick={() => void run(async () => { await call("POST", `/books/${book.id}/years/${e.yearId}/post`, { ids: [id] }); await Promise.all([entry.reload(), reload()]); })}>Valider</button>
          <button onClick={() => setMode("edit")}>Modifier</button>
          <button className="danger" disabled={busy} onClick={() => { if (confirm("Supprimer ce brouillon ?")) void run(async () => { await call("DELETE", url); await reload(); go(back); }); }}>Supprimer</button>
        </div>}
        {e.status === "POSTED" && canEdit && !e.reversedBy && !e.opening && mode !== "reverse" && <div><button onClick={() => setMode("reverse")}>Annuler cette écriture</button></div>}
        {mode === "reverse" && <form className="row" onSubmit={(f) => { f.preventDefault(); const day = new FormData(f.currentTarget).get("day"); void run(async () => { const inverse = await call<Entry>("POST", `${url}/reverse`, { day }); await reload(); setMode(undefined); go(`/b/${book.id}/ecritures/${inverse.id}`); }); }}>
          <label>Date de l'annulation<input type="date" name="day" required min={e.day} defaultValue={today() < e.day ? e.day : today()} /></label><button className="primary" disabled={busy}>Créer l'écriture inverse</button><button type="button" onClick={() => setMode(undefined)}>Fermer</button>
        </form>}
        <ErrorText error={error} />
      </section>
    );
  }}</Loaded>;
}
