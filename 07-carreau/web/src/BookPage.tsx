import { type ChangeEvent, type ClipboardEvent, type KeyboardEvent, useEffect, useMemo, useReducer, useRef, useState } from "react";
import { api, Live } from "./api";
import { Book, type Edit, type OperationMessage } from "./book";
import { parseTable, writeTable } from "./clipboard";
import { Grid, ROW_HEIGHT, type Selection } from "./Grid";
import { Help } from "./Help";
import { boxName, boxOf, clampPoint, COLS, expectsRef, movePoint, type Point, ROWS, type Structure } from "./refs";
import { Share } from "./Share";
import { messageOf } from "./ui";

/** Saisie en cours. typed : commencée en tapant, les flèches valident donc et passent à la cellule voisine. */
interface Editing { at: Point; value: string; typed: boolean; from: "cell" | "bar" }
interface Clip { text: string; top: number; left: number; inputs: string[][]; cut: boolean }
interface State { active: Point; anchor: Point; editing?: Editing }

const single = (p: Point): State => ({ active: p, anchor: p });

export function BookPage({ id }: { id: number }) {
  const [revision, refresh] = useReducer((n: number) => n + 1, 0);
  const [state, setState] = useState<State>(single({ row: 0, col: 0 }));
  const [online, setOnline] = useState(false);
  const [gone, setGone] = useState("");
  const [problem, setProblem] = useState("");
  const [panel, setPanel] = useState<"share" | "help">();
  const cellInput = useRef<HTMLInputElement>(null);
  const barInput = useRef<HTMLInputElement>(null);
  const clip = useRef<Clip | undefined>(undefined);
  /** Référence insérée à la souris dans la formule en cours, remplaçable tant qu'on ne tape rien d'autre. */
  const pointing = useRef<{ start: number; end: number; from: Point } | undefined>(undefined);
  const leaving = useRef(false);

  const live = useRef<Live | undefined>(undefined);
  const book = useMemo(() => new Book(
    (operation: OperationMessage) => live.current?.send({ operation }),
    setProblem,
    (s: Structure, mine) => setState((old) => {
      const follow = (p: Point) => movePoint(p, s);
      const editing = old.editing && (follow(old.editing.at) ? { ...old.editing, at: follow(old.editing.at)! } : undefined);
      // Après sa propre insertion, on reste sur la ligne neuve ; après celle d'un autre, on suit son contenu.
      if (mine) return { ...old, editing };
      return { active: follow(old.active) ?? old.active, anchor: follow(old.anchor) ?? old.anchor, editing };
    }),
  ), []);

  useEffect(() => {
    const connection = new Live(id, {
      message: (m) => { book.receive(m); refresh(); },
      online: setOnline,
      gone: setGone,
    });
    live.current = connection;
    return () => connection.stop();
  }, [id, book]);

  const { active, anchor, editing } = state;
  const box = boxOf(active, anchor);
  const selection: Selection = { active, box };

  useEffect(() => { live.current?.send({ row: active.row, col: active.col }); }, [active.row, active.col, book.you]);
  useEffect(() => { document.title = book.title ? `${book.title} | Carreau` : "Carreau"; }, [book.title]);
  useEffect(() => {
    if (book.unsaved === 0) return;
    const warn = (e: BeforeUnloadEvent) => e.preventDefault();
    addEventListener("beforeunload", warn);
    return () => removeEventListener("beforeunload", warn);
  }, [book.unsaved]);
  useEffect(() => { cellInput.current?.focus({ preventScroll: true }); }, [book.loaded]);

  const focusGrid = () => cellInput.current?.focus({ preventScroll: true });

  function change(structure: Structure | null, edits: Edit[]) {
    setProblem("");
    book.apply({ structure, edits });
    refresh();
  }

  function begin(value: string, typed: boolean, from: "cell" | "bar" = "cell") {
    if (!book.editable) return;
    pointing.current = undefined;
    setState((s) => ({ ...s, anchor: s.active, editing: { at: s.active, value, typed, from } }));
  }

  const currentInput = () => book.cell(active.row, active.col)?.input ?? "";

  /** Valide la saisie, puis se déplace. */
  function commit(rows = 0, cols = 0, focus = true) {
    pointing.current = undefined;
    if (editing) {
      const value = editing.value.trim();
      if (value !== (book.cell(editing.at.row, editing.at.col)?.input ?? "")) change(null, [{ ...editing.at, input: value }]);
    }
    const from = editing?.at ?? active;
    setState(single(clampPoint({ row: from.row + rows, col: from.col + cols })));
    if (focus) focusGrid();
  }

  function cancel() {
    pointing.current = undefined;
    setState((s) => ({ ...s, editing: undefined }));
    focusGrid();
  }

  function go(rows: number, cols: number, extend: boolean) {
    setState((s) => {
      if (extend) return { ...s, anchor: clampPoint({ row: s.anchor.row + rows, col: s.anchor.col + cols }) };
      return single(clampPoint({ row: s.active.row + rows, col: s.active.col + cols }));
    });
  }

  /** Ctrl + flèche : saute au bord du bloc de cellules remplies, ou au prochain bloc. */
  function jump(rows: number, cols: number, extend: boolean) {
    const start = extend ? anchor : active;
    let { row, col } = start;
    const inside = (r: number, c: number) => r >= 0 && c >= 0 && r < ROWS && c < COLS;
    const inBlock = inside(row + rows, col + cols) && book.filled(row, col) && book.filled(row + rows, col + cols);
    while (inside(row + rows, col + cols)) {
      if (inBlock && !book.filled(row + rows, col + cols)) break;
      row += rows;
      col += cols;
      if (!inBlock && book.filled(row, col)) break;
    }
    go(row - start.row, col - start.col, extend);
  }

  const clear = () => {
    const edits: Edit[] = [];
    for (let row = box.top; row <= box.bottom; row++) for (let col = box.left; col <= box.right; col++) if (book.filled(row, col)) edits.push({ row, col, input: "" });
    change(null, edits);
  };

  const ARROWS: Record<string, [number, number]> = { ArrowUp: [-1, 0], ArrowDown: [1, 0], ArrowLeft: [0, -1], ArrowRight: [0, 1] };

  function onKeyDown(e: KeyboardEvent<HTMLInputElement>) {
    if (e.nativeEvent.isComposing) return;
    const command = e.ctrlKey || e.metaKey;
    const arrow = ARROWS[e.key];
    const run = (action: () => void) => { e.preventDefault(); action(); };
    if (editing) {
      if (e.key === "Enter") run(() => commit(e.shiftKey ? -1 : 1));
      else if (e.key === "Tab") run(() => commit(0, e.shiftKey ? -1 : 1));
      else if (e.key === "Escape") run(cancel);
      else if (arrow && editing.typed && !editing.value.startsWith("=")) run(() => commit(...arrow));
      return;
    }
    if (e.currentTarget === barInput.current) {
      // Tant que rien n'est modifié, la barre se comporte comme un champ ordinaire.
      if (e.key === "Enter" || e.key === "Escape") run(focusGrid);
      return;
    }
    if (e.key === "Shift") return;
    if (e.key === "Escape") { leaving.current = true; return; }
    if (e.key === "Tab") {
      // Échap puis Tab quitte la feuille : sans cela, le clavier y serait enfermé.
      if (leaving.current) leaving.current = false;
      else run(() => go(0, e.shiftKey ? -1 : 1, false));
      return;
    }
    leaving.current = false;
    if (arrow) run(() => (command ? jump(...arrow, e.shiftKey) : go(...arrow, e.shiftKey)));
    else if (command && !e.altKey) {
      const key = e.key.toLowerCase();
      if (key === "z" && !e.shiftKey) run(() => { book.undo(); refresh(); });
      else if (key === "y" || (key === "z" && e.shiftKey)) run(() => { book.redo(); refresh(); });
      else if (e.key === "Home") run(() => setState(single({ row: 0, col: 0 })));
      else if (key === "a") run(() => setState({ active: { row: 0, col: 0 }, anchor: { row: ROWS - 1, col: COLS - 1 } }));
    } else if (e.key === "Enter" || e.key === "F2") run(() => begin(currentInput(), false));
    else if (e.key === "Delete" || e.key === "Backspace") run(clear);
    else if (e.key === "Home") run(() => go(0, -COLS, e.shiftKey));
    else if (e.key === "PageDown" || e.key === "PageUp") run(() => go((e.key === "PageDown" ? 1 : -1) * Math.floor((innerHeight - 220) / ROW_HEIGHT), 0, e.shiftKey));
  }

  function onInput(e: ChangeEvent<HTMLInputElement>, from: "cell" | "bar") {
    pointing.current = undefined;
    const value = e.target.value;
    if (editing) setState((s) => ({ ...s, editing: s.editing && { ...s.editing, value } }));
    else begin(value, from === "cell", from);
  }

  // Souris

  /** En pleine formule, cliquer une cellule insère sa référence. Renvoie true si c'est le cas. */
  function point(p: Point, extend: boolean): boolean {
    if (!editing?.value.startsWith("=")) return false;
    const input = editing.from === "bar" ? barInput.current! : cellInput.current!;
    let target = pointing.current;
    if (!target) {
      const caret = input.selectionStart ?? editing.value.length;
      if (extend || !expectsRef(editing.value, caret)) return false;
      target = { start: caret, end: caret, from: p };
    } else if (!extend) target = { ...target, from: p };
    const name = boxName(boxOf(target.from, p));
    const value = editing.value.slice(0, target.start) + name + editing.value.slice(target.end);
    pointing.current = { ...target, end: target.start + name.length };
    setState((s) => ({ ...s, editing: s.editing && { ...s.editing, value } }));
    requestAnimationFrame(() => { input.focus({ preventScroll: true }); input.setSelectionRange(target.start + name.length, target.start + name.length); });
    return true;
  }

  function onPick(p: Point, extend: boolean) {
    if (point(p, false)) return;
    if (editing) commit();
    setState((s) => (extend ? { ...s, anchor: p, editing: undefined } : single(p)));
    focusGrid();
  }
  function onExtend(p: Point) {
    if (editing) { if (pointing.current) point(p, true); return; }
    setState((s) => (s.anchor.row === p.row && s.anchor.col === p.col ? s : { ...s, anchor: p }));
  }
  function onHeader(axis: "ROW" | "COL", index: number, extend: boolean) {
    if (editing) commit();
    setState((s) => {
      const first = extend ? s.active : axis === "ROW" ? { row: index, col: 0 } : { row: 0, col: index };
      return axis === "ROW" ? { active: { row: first.row, col: 0 }, anchor: { row: index, col: COLS - 1 } } : { active: { row: 0, col: first.col }, anchor: { row: ROWS - 1, col: index } };
    });
    focusGrid();
  }

  // Presse-papiers

  function onCopy(e: ClipboardEvent, cut: boolean) {
    if (editing) return;
    e.preventDefault();
    // Une ligne ou une colonne entière se copie jusqu'à sa dernière cellule remplie.
    let bottom = box.top;
    let right = box.left;
    for (let r = box.top; r <= box.bottom; r++) for (let c = box.left; c <= box.right; c++) if (book.filled(r, c)) { bottom = Math.max(bottom, r); right = Math.max(right, c); }
    const texts: string[][] = [];
    const inputs: string[][] = [];
    for (let r = box.top; r <= bottom; r++) {
      const cells = Array.from({ length: right - box.left + 1 }, (_, i) => book.cell(r, box.left + i));
      texts.push(cells.map((c) => c?.text ?? ""));
      inputs.push(cells.map((c) => c?.input ?? ""));
    }
    const text = writeTable(texts);
    e.clipboardData.setData("text/plain", text);
    clip.current = { text, top: box.top, left: box.left, inputs, cut };
    if (cut && book.editable) clear();
  }

  function onPaste(e: ClipboardEvent) {
    if (editing) return;
    e.preventDefault();
    const text = e.clipboardData.getData("text/plain");
    if (!text || !book.editable) return;
    // Copié ici même : on colle les formules, décalées sauf si elles ont été coupées. Venu d'ailleurs : on colle les valeurs.
    const own = clip.current?.text === text.replace(/\r\n/g, "\n") ? clip.current : undefined;
    const source = own?.inputs ?? parseTable(text);
    const height = source.length;
    const width = Math.max(...source.map((r) => r.length));
    // Une seule cellule remplit toute la sélection.
    const fill = height === 1 && width === 1;
    const rows = fill ? box.bottom - box.top + 1 : height;
    const cols = fill ? box.right - box.left + 1 : width;
    if (box.top + rows > ROWS || box.left + cols > COLS) {
      setProblem("Rien n'a été collé : le contenu dépasserait le bord de la feuille.");
      return;
    }
    const edits: Edit[] = [];
    for (let r = 0; r < rows; r++) {
      for (let c = 0; c < cols; c++) {
        const input = (fill ? source[0]![0] : source[r]![c]) ?? "";
        const row = box.top + r;
        const col = box.left + c;
        if (input === "" && !book.filled(row, col)) continue;
        edits.push({ row, col, input, ...(own && !own.cut && { shiftRows: row - own.top - (fill ? 0 : r), shiftCols: col - own.left - (fill ? 0 : c) }) });
      }
    }
    change(null, edits);
    setState({ active: { row: box.top, col: box.left }, anchor: { row: box.top + rows - 1, col: box.left + cols - 1 } });
  }

  if (gone) return <main className="page"><h1>Classeur fermé</h1><p role="alert" className="error">{gone}</p><p><a href="#/">Revenir à mes classeurs</a></p></main>;

  const others = book.people.filter((p) => p.key !== book.you);
  const height = box.bottom - box.top + 1;
  const width = box.right - box.left + 1;
  const rowsWord = height > 1 ? `${height} lignes` : "la ligne";
  const colsWord = width > 1 ? `${width} colonnes` : "la colonne";
  const structure = (axis: "ROW" | "COL", insert: boolean) => {
    change({ axis, insert, index: axis === "ROW" ? box.top : box.left, count: axis === "ROW" ? height : width }, []);
    // Une sélection de lignes supprimées ne doit pas servir à en supprimer d'autres par mégarde.
    if (!insert) setState(single({ row: box.top, col: box.left }));
    focusGrid();
  };
  const locked = !book.editable || !online || Boolean(editing);
  const common = { readOnly: !book.editable, onKeyDown };

  return (
    <div className="book">
      <div className="titlebar">
        <a href="#/" className="back">Classeurs</a>
        <input className="title" aria-label="Titre du classeur" key={book.title} defaultValue={book.title} maxLength={100} readOnly={!book.editable}
          onKeyDown={(e) => { if (e.key === "Enter") e.currentTarget.blur(); }}
          onBlur={(e) => {
            const input = e.currentTarget;
            const title = input.value.trim();
            if (!title || title === book.title) input.value = book.title;
            else api.rename(id, title).catch((x) => { input.value = book.title; setProblem(messageOf(x)); });
          }} />
        <p role="status" className={book.loaded && !online ? "offline" : ""}>{!book.loaded ? "Ouverture…" : !online ? `Hors connexion${book.unsaved ? `, ${book.unsaved} modification${book.unsaved > 1 ? "s" : ""} en attente` : ""}` : book.unsaved ? "Enregistrement…" : book.editable ? "Enregistré" : "Lecture seule"}</p>
        {others.length > 0 && <ul className="people" aria-label="Aussi présents">{others.map((p, i) => <li key={p.key} className={`tone${i % 4}`}>{p.name}</li>)}</ul>}
        <div className="actions">
          <a className="button" href={`/api/classeurs/${id}/export.csv`} download>Exporter en CSV</a>
          <button onClick={() => setPanel("help")}>Aide</button>
          {book.role === "OWNER" && <button className="primary" onClick={() => setPanel("share")}>Partager</button>}
        </div>
      </div>
      {book.editable && (
        <div className="toolbar" role="toolbar" aria-label="Modifier la feuille">
          <button disabled={!book.canUndo || locked} onClick={() => { book.undo(); refresh(); focusGrid(); }}>Annuler</button>
          <button disabled={!book.canRedo || locked} onClick={() => { book.redo(); refresh(); focusGrid(); }}>Rétablir</button>
          <button disabled={locked || height === ROWS} onClick={() => structure("ROW", true)}>Insérer {height > 1 ? rowsWord : "une ligne"}</button>
          <button disabled={locked || height === ROWS} onClick={() => structure("ROW", false)}>Supprimer {rowsWord}</button>
          <button disabled={locked || width === COLS} onClick={() => structure("COL", true)}>Insérer {width > 1 ? colsWord : "une colonne"}</button>
          <button disabled={locked || width === COLS} onClick={() => structure("COL", false)}>Supprimer {colsWord}</button>
        </div>
      )}
      <div className="bar">
        <span className="where" aria-hidden="true">{boxName(editing ? boxOf(editing.at, editing.at) : box)}</span>
        <input ref={barInput} aria-label="Contenu de la cellule" autoComplete="off" spellCheck={false} maxLength={2000} value={editing ? editing.value : currentInput()} placeholder={book.editable ? "Valeur, ou formule commençant par =" : ""}
          {...common} onChange={(e) => onInput(e, "bar")}
          onBlur={(e) => { if (editing?.from === "bar" && e.relatedTarget !== cellInput.current) commit(0, 0, false); }} />
      </div>
      {problem && <p role="alert" className="error notice">{problem} <button className="link" onClick={() => { setProblem(""); focusGrid(); }}>Fermer</button></p>}
      <Grid book={book} revision={revision} selection={selection} others={others} onPick={onPick} onExtend={onExtend} onOpen={() => { if (!editing) begin(currentInput(), false); }} onHeader={onHeader}
        editor={{
          ref: cellInput, editing: Boolean(editing), value: editing?.value ?? "", at: editing?.at ?? active,
          props: { ...common, onChange: (e: ChangeEvent<HTMLInputElement>) => onInput(e, "cell"), onCopy: (e: ClipboardEvent) => onCopy(e, false), onCut: (e: ClipboardEvent) => onCopy(e, true), onPaste },
        }} />
      {panel === "share" && <Share id={id} onClose={() => { setPanel(undefined); focusGrid(); }} />}
      {panel === "help" && <Help onClose={() => { setPanel(undefined); focusGrid(); }} />}
    </div>
  );
}
