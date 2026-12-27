import { type FormEvent, useEffect, useRef } from "react";
import { dayOf, go, Loaded, plural, query, useData, useLocation, useTitle } from "./lib";
import { Marked } from "./marks";
import { type Answer, type Collection, type Count, TYPES, type Type } from "./types";

export function SearchBox({ big, focus }: { big?: boolean; focus?: boolean }) {
  const { searchParams, pathname } = useLocation();
  const asked = pathname === "/" || pathname.startsWith("/documents/") ? searchParams.get("q") ?? "" : "";
  const input = useRef<HTMLInputElement>(null);
  useEffect(() => {
    // « / » place le curseur dans la recherche, sauf si l'on est en train d'écrire ailleurs.
    const listen = (e: KeyboardEvent) => {
      if (e.key !== "/" || e.ctrlKey || e.metaKey || (e.target as Element).closest("input, textarea, select")) return;
      e.preventDefault();
      input.current?.select();
    };
    addEventListener("keydown", listen);
    return () => removeEventListener("keydown", listen);
  }, []);
  function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const q = String(new FormData(e.currentTarget).get("q")).trim();
    const keep = pathname === "/" ? { collection: searchParams.getAll("collection"), type: searchParams.getAll("type"), year: searchParams.getAll("year"), sort: searchParams.get("sort") } : {};
    go(q ? `/${query({ q, ...keep })}` : "/");
  }
  return (
    <form role="search" className={big ? "search big" : "search"} onSubmit={submit}>
      <input ref={input} name="q" type="search" key={asked} defaultValue={asked} maxLength={1000} aria-label="Chercher dans les documents" placeholder="Un mot, une phrase…" autoComplete="off" autoFocus={focus} />
      <button className="primary">Chercher</button>
    </form>
  );
}

export function SearchPage() {
  const { searchParams } = useLocation();
  const active = searchParams.size > 0;
  const collections = useData<Collection[]>("/collections");
  useTitle(searchParams.get("q") ?? "");
  if (active) return <Results collections={collections.data ?? []} />;
  return (
    <main className="page home">
      <SearchBox big focus />
      <Syntax />
      <Loaded from={collections}>{(list) => list.length === 0 ? <p className="empty">Commencez par <a href="/collections">créer une collection</a> et y déposer vos documents.</p> : (
        <section><h2>Vos collections</h2><ul className="tiles">{list.map((c) => <li key={c.id}><a href={`/collections/${c.id}`}><strong>{c.name}</strong><span>{plural(c.documents, "document")}</span></a></li>)}</ul></section>
      )}</Loaded>
    </main>
  );
}

const Syntax = () => (
  <details className="syntax"><summary>Préciser une recherche</summary>
    <dl>
      <div><dt>"état des lieux"</dt><dd>ces mots, à la suite</dd></div>
      <div><dt>loyer -garage</dt><dd>sans le mot garage</dd></div>
      <div><dt>loyer OU charges</dt><dd>l'un ou l'autre</dd></div>
      <div><dt>factur*</dt><dd>tout ce qui commence ainsi</dd></div>
      <div><dt>titre:bail</dt><dd>dans le titre seulement</dd></div>
    </dl>
    <p>Accents, majuscules, pluriels et féminins ne comptent pas.</p>
  </details>
);

function Results({ collections }: { collections: Collection[] }) {
  const { searchParams, search } = useLocation();
  const answer = useData<Answer>(`/search${search}`);
  const q = searchParams.get("q") ?? "";
  const set = (name: string, value: string | null) => {
    const next = new URLSearchParams(searchParams);
    next.delete("page");
    if (value === null) next.delete(name);
    else if (name === "sort" || name === "page") next.set(name, value);
    else if (next.has(name, value)) next.delete(name, value);
    else next.append(name, value);
    return `/${next.size ? `?${next}` : ""}`;
  };
  const page = Number(searchParams.get("page") ?? 1);
  const filtered = ["collection", "type", "year"].some((n) => searchParams.has(n));
  const nameOf = (id: string) => collections.find((c) => String(c.id) === id)?.name ?? "Collection";
  return (
    <main className="page results">
      <SearchBox big />
      <Loaded from={answer}>{(a) => (
        <>
          <aside aria-label="Filtres">
            <Facet title="Collection" name="collection" counts={a.collections} label={(c) => c.label ?? nameOf(c.value)} missing={nameOf} chosen={searchParams} to={set} />
            <Facet title="Type" name="type" counts={a.types} label={(c) => TYPES[c.value as Type]} missing={(v) => TYPES[v as Type] ?? v} chosen={searchParams} to={set} />
            <Facet title="Année" name="year" counts={a.years} label={(c) => c.value} missing={(v) => v} chosen={searchParams} to={set} />
          </aside>
          <section className="hits" aria-label="Résultats">
            <div className="line"><p role="status">{a.total === 0 ? "Aucun document trouvé" : plural(a.total, "document")}{q && <> pour <strong>{q}</strong></>}</p>
              {a.total > 1 && q && <nav aria-label="Tri" className="switch"><a href={set("sort", null)} aria-current={searchParams.get("sort") !== "date" ? "true" : undefined}>Pertinence</a><a href={set("sort", "date")} aria-current={searchParams.get("sort") === "date" ? "true" : undefined}>Date</a></nav>}
            </div>
            {a.correction && <p>Essayez plutôt <a href={`/${query({ q: a.correction })}`}><strong>{a.correction}</strong></a></p>}
            {a.total === 0 && filtered && <p><a href={`/${query({ q })}`}>Chercher sans les filtres</a></p>}
            {a.total === 0 && !a.correction && !filtered && <p className="muted">Vérifiez l'orthographe, ou gardez seulement les mots les plus importants.</p>}
            <ol>{a.hits.map((h) => (
              <li key={h.id}>
                <h2><a href={`/documents/${h.id}${query({ q, page: h.page })}`}><Marked text={h.title} marks={h.titleMarks} /></a></h2>
                <p className="meta">{TYPES[h.type]}{h.day && `, ${dayOf(h.day)}`} · {nameOf(String(h.collectionId))}{h.page && ` · page ${h.page} sur ${h.pages}`}</p>
                <p className="snippet">{h.snippet.offset > 0 && "… "}<Marked text={h.snippet.text.replace(/[\n\f]/g, " ")} marks={h.snippet.marks} />{h.cut && " …"}</p>
              </li>
            ))}</ol>
            {a.pages > 1 && <nav className="line" aria-label="Pages">{page > 1 ? <a className="button" href={set("page", String(page - 1))}>Page précédente</a> : <span />}<span>Page {page} sur {a.pages}</span>{page < a.pages ? <a className="button" href={set("page", String(page + 1))}>Page suivante</a> : <span />}</nav>}
          </section>
        </>
      )}</Loaded>
    </main>
  );
}

function Facet({ title, name, counts, label, missing, chosen, to }: { title: string; name: string; counts: Count[]; label: (c: Count) => string; missing: (value: string) => string; chosen: URLSearchParams; to: (name: string, value: string) => string }) {
  // Un filtre choisi qui ne donne plus rien doit rester visible pour pouvoir être retiré.
  const lost = chosen.getAll(name).filter((v) => !counts.some((c) => c.value === v)).map((value) => ({ value, label: missing(value), count: 0 }));
  const all = [...counts.map((c) => ({ ...c, label: label(c) })), ...lost];
  if (all.length < 2 && !chosen.has(name)) return null;
  return (
    <section><h3>{title}</h3><ul>{all.map((c) => {
      const on = chosen.has(name, c.value);
      return <li key={c.value}><a href={to(name, c.value)} aria-current={on ? "true" : undefined}><span>{c.label}</span><span className="count">{c.count.toLocaleString("fr-FR")}</span></a></li>;
    })}</ul></section>
  );
}
