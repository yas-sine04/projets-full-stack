import { type FormEvent, useEffect, useMemo, useState } from "react";
import { Ago, call, dayOf, ErrorText, go, Loaded, query, sizeOf, useAction, useData, useLocation, useTitle } from "./lib";
import { type Mark, Marked } from "./marks";
import { type Collection, type Doc, TYPES, type Type } from "./types";

interface PageText { text: string; marks: Mark[] }

export function DocumentPage({ id }: { id: number }) {
  const document = useData<Doc>(`/documents/${id}`);
  const collections = useData<Collection[]>("/collections");
  const [editing, setEditing] = useState(false);
  const { busy, error, run } = useAction();
  useTitle(document.data?.title ?? "");
  return <Loaded from={document}>{(d) => {
    const collection = collections.data?.find((c) => c.id === d.collectionId);
    const canEdit = collection !== undefined && collection.role !== "READER";
    return (
      <main className="page document">
        <header>
          <p className="meta"><a href={`/collections/${d.collectionId}`}>{collection?.name ?? "Collection"}</a></p>
          {editing ? <Edit document={d} close={() => setEditing(false)} reload={document.reload} /> : <h1>{d.title}</h1>}
          <p className="meta">{TYPES[d.type]}, {sizeOf(d.size)}{d.day && ` · ${dayOf(d.day)}`}{d.pages > 1 && ` · ${d.pages} pages`} · ajouté <Ago date={d.addedAt} />{d.addedBy && ` par ${d.addedBy}`}</p>
          <div className="row">
            {d.type === "PDF" && <a className="button" href={`/api/documents/${id}/file`} target="_blank">Ouvrir le PDF</a>}
            <a className="button" href={`/api/documents/${id}/file?download`} download={d.fileName}>Télécharger</a>
            {canEdit && !editing && <button onClick={() => setEditing(true)}>Modifier la fiche</button>}
            {canEdit && <button className="danger" disabled={busy} onClick={() => { if (confirm(`Supprimer « ${d.title} » ? Le fichier sera effacé.`)) void run(async () => { await call("DELETE", `/documents/${id}`); go(`/collections/${d.collectionId}`); }); }}>Supprimer</button>}
          </div>
          <ErrorText error={error} />
          {d.note && <p className="note">{d.note}</p>}
        </header>
        {d.status === "READY" || d.status === "INDEXING" ? <Text id={id} type={d.type} /> : <p className="empty">Ce document n'a pas encore été lu.</p>}
        <Similar id={id} />
      </main>
    );
  }}</Loaded>;
}

function Edit({ document: d, close, reload }: { document: Doc; close: () => void; reload: () => Promise<void> }) {
  const { busy, error, run } = useAction();
  function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const body = Object.fromEntries(new FormData(e.currentTarget));
    void run(async () => { await call("PATCH", `/documents/${d.id}`, body); await reload(); close(); });
  }
  return (
    <form className="row" onSubmit={submit}>
      <label className="wide">Titre<input name="title" defaultValue={d.title} required maxLength={300} autoFocus /></label>
      <label>Date du document<input name="day" type="date" defaultValue={d.day ?? ""} /></label>
      <button className="primary" disabled={busy}>Enregistrer</button><button type="button" onClick={close}>Abandonner</button>
      <ErrorText error={error} />
    </form>
  );
}

function Text({ id, type }: { id: number; type: Type }) {
  const { searchParams } = useLocation();
  const q = searchParams.get("q") ?? "";
  const wanted = Number(searchParams.get("page") ?? 1);
  const pages = useData<PageText[]>(`/documents/${id}/text${query({ q })}`);
  // Numéro du premier surlignage de chaque page.
  const firsts = useMemo(() => {
    let sum = 0;
    return pages.data?.map((p) => { const first = sum; sum += p.marks.length; return first; }) ?? [];
  }, [pages.data]);
  const total = pages.data?.reduce((sum, p) => sum + p.marks.length, 0) ?? 0;
  const [active, setActive] = useState<number>();
  useEffect(() => {
    if (!pages.data) return;
    // Arrive directement au passage annoncé par la recherche.
    setActive(total > 0 ? Math.min(firsts[wanted - 1] ?? 0, total - 1) : undefined);
  }, [pages.data, total, firsts, wanted]);
  useEffect(() => { if (active !== undefined) document.querySelector(`[data-mark="${active}"]`)?.scrollIntoView({ block: "center" }); }, [active]);
  const move = (step: number) => setActive((a) => ((a ?? 0) + step + total) % total);
  return (
    <section className="text" aria-label="Texte du document">
      {q && pages.data && (
        <div className="finder" role="group" aria-label="Passages trouvés">
          {total === 0 ? <span>Rien dans le texte pour <strong>{q}</strong></span> : <><span role="status">Passage {(active ?? 0) + 1} sur {total}</span><button onClick={() => move(-1)}>Précédent</button><button onClick={() => move(1)}>Suivant</button></>}
          <a href={`/documents/${id}`}>Ne plus surligner</a>
        </div>
      )}
      <Loaded from={pages}>{(list) => list.every((p) => !p.text) ? <p className="empty">Aucun texte à afficher.</p> : list.map((p, i) => (
        <article key={i} className="sheet">
          {list.length > 1 && <p className="folio">{type === "SLIDES" ? "Planche" : "Page"} {i + 1}{type === "PDF" && <> · <a href={`/api/documents/${id}/file#page=${i + 1}`} target="_blank" aria-label={`Voir la page ${i + 1} dans le PDF`}>voir dans le PDF</a></>}</p>}
          <div className="body"><Marked text={p.text} marks={p.marks} first={firsts[i]} active={active} /></div>
        </article>
      ))}</Loaded>
    </section>
  );
}

function Similar({ id }: { id: number }) {
  const { data } = useData<{ id: number; title: string; type: Type; day: string | null }[]>(`/documents/${id}/similar`);
  if (!data?.length) return null;
  return <aside><h2>Documents proches</h2><ul>{data.map((d) => <li key={d.id}><a href={`/documents/${d.id}`}>{d.title}</a><p className="meta">{TYPES[d.type]}{d.day && `, ${dayOf(d.day)}`}</p></li>)}</ul></aside>;
}

