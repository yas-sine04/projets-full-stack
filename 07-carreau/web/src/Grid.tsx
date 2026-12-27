import { memo, type PointerEvent, type RefObject, useEffect, useLayoutEffect, useRef, useState } from "react";
import type { Book, Cell, Person } from "./book";
import { type Box, boxName, cellName, columnName, COLS, inBox, type Point, ROWS } from "./refs";

export const COL_WIDTH = 136;
export const ROW_HEIGHT = 30;
const HEAD_WIDTH = 52;
const MARGIN = 4;

export interface Selection { active: Point; box: Box }

const CellView = memo(function CellView({ row, col, cell, selected, active }: { row: number; col: number; cell?: Cell & { pending?: boolean }; selected: boolean; active: boolean }) {
  const kind = cell?.kind.toLowerCase() ?? "";
  return (
    <div role="gridcell" aria-colindex={col + 2} aria-selected={selected} data-cell={cellName({ row, col })} title={cell && cell.text.length > 16 ? cell.text : undefined}
      className={`cell ${kind}${cell?.pending ? " pending" : ""}${selected ? " selected" : ""}${active ? " active" : ""}`} style={{ left: HEAD_WIDTH + col * COL_WIDTH }}>
      {cell?.text}
    </div>
  );
}, (a, b) => a.cell === b.cell && a.selected === b.selected && a.active === b.active && a.row === b.row && a.col === b.col);

/** N'affiche que les cellules visibles : la feuille en compte 104 000. */
export function Grid({ book, revision, selection, editor, others, onPick, onExtend, onOpen, onHeader }: {
  book: Book;
  revision: number;
  selection: Selection;
  /** Champ de saisie, posé sur la cellule active. */
  editor: { ref: RefObject<HTMLInputElement | null>; editing: boolean; value: string; at: Point; props: object };
  others: Person[];
  /** Renvoie false si le clic a servi à autre chose qu'à changer de cellule. */
  onPick: (p: Point, extend: boolean) => void;
  onExtend: (p: Point) => void;
  onOpen: () => void;
  onHeader: (axis: "ROW" | "COL", index: number, extend: boolean) => void;
}) {
  const scroller = useRef<HTMLDivElement>(null);
  const [view, setView] = useState({ top: 0, left: 0, width: 1200, height: 700 });
  const dragging = useRef(false);

  useLayoutEffect(() => {
    const element = scroller.current!;
    const update = () => setView({ top: element.scrollTop, left: element.scrollLeft, width: element.clientWidth, height: element.clientHeight });
    update();
    const observer = new ResizeObserver(update);
    observer.observe(element);
    element.addEventListener("scroll", update, { passive: true });
    return () => {
      observer.disconnect();
      element.removeEventListener("scroll", update);
    };
  }, []);

  // Garde la cellule active visible, sans passer sous les en-têtes.
  const { row, col } = selection.active;
  useEffect(() => {
    const element = scroller.current!;
    const top = row * ROW_HEIGHT;
    const left = col * COL_WIDTH;
    if (top < element.scrollTop) element.scrollTop = top;
    else if (top + 2 * ROW_HEIGHT > element.scrollTop + element.clientHeight) element.scrollTop = top + 2 * ROW_HEIGHT - element.clientHeight;
    if (left < element.scrollLeft) element.scrollLeft = left;
    else if (left + COL_WIDTH + HEAD_WIDTH > element.scrollLeft + element.clientWidth) element.scrollLeft = Math.min(left, left + COL_WIDTH + HEAD_WIDTH - element.clientWidth);
  }, [row, col]);

  const rows: number[] = [];
  const cols: number[] = [];
  for (let r = Math.max(0, Math.floor(view.top / ROW_HEIGHT) - MARGIN); r < Math.min(ROWS, Math.ceil((view.top + view.height) / ROW_HEIGHT) + MARGIN); r++) rows.push(r);
  for (let c = Math.max(0, Math.floor(view.left / COL_WIDTH) - 1); c < Math.min(COLS, Math.ceil((view.left + view.width) / COL_WIDTH) + 1); c++) cols.push(c);

  function pointAt(e: PointerEvent): Point | undefined {
    const box = scroller.current!.getBoundingClientRect();
    const x = e.clientX - box.left - HEAD_WIDTH;
    const y = e.clientY - box.top - ROW_HEIGHT;
    if (x < 0 || y < 0) return undefined;
    const point = { row: Math.floor((y + scroller.current!.scrollTop) / ROW_HEIGHT), col: Math.floor((x + scroller.current!.scrollLeft) / COL_WIDTH) };
    return point.row < ROWS && point.col < COLS ? point : undefined;
  }

  const { box, active } = selection;
  return (
    <div className="scroller" ref={scroller} data-revision={revision}
      // Cliquer dans la feuille ne retire pas le focus au champ où une formule est en cours.
      onMouseDown={(e) => { if (e.target !== editor.ref.current) e.preventDefault(); }}
      onPointerDown={(e) => {
        const header = (e.target as HTMLElement).closest<HTMLElement>("[data-axis]");
        if (header) {
          e.preventDefault();
          onHeader(header.dataset.axis as "ROW" | "COL", Number(header.dataset.index), e.shiftKey);
          return;
        }
        if (e.button !== 0 || (editor.editing && e.target === editor.ref.current)) return;
        const point = pointAt(e);
        if (!point) return;
        // Au doigt, glisser fait défiler la feuille.
        if (e.pointerType === "mouse") {
          e.preventDefault();
          dragging.current = true;
          onPick(point, e.shiftKey);
        }
      }}
      onClick={(e) => {
        if ((e.nativeEvent as globalThis.PointerEvent).pointerType === "mouse") return;
        const point = pointAt(e as unknown as PointerEvent);
        if (point && !(editor.editing && e.target === editor.ref.current) && !(e.target as HTMLElement).closest("[data-axis]")) onPick(point, false);
      }}
      onPointerMove={(e) => {
        if (!dragging.current) return;
        if (e.buttons === 0) dragging.current = false;
        else {
          const point = pointAt(e);
          if (point) onExtend(point);
        }
      }}
      onPointerUp={() => { dragging.current = false; }}
      onDoubleClick={(e) => { if (pointAt(e as unknown as PointerEvent)) onOpen(); }}>
      <div role="grid" aria-label="Feuille de calcul" aria-rowcount={ROWS + 1} aria-colcount={COLS + 1} aria-readonly={!book.editable} className="sheet" style={{ width: HEAD_WIDTH + COLS * COL_WIDTH, height: (ROWS + 1) * ROW_HEIGHT }}>
        <div role="row" aria-rowindex={1} className="heads">
          <div className="corner" role="columnheader" aria-label="Lignes" />
          {cols.map((c) => (
            <div key={c} role="columnheader" data-axis="COL" data-index={c} className={`head${c >= box.left && c <= box.right ? " on" : ""}`} style={{ left: HEAD_WIDTH + c * COL_WIDTH }}>{columnName(c)}</div>
          ))}
        </div>
        {rows.map((r) => (
          <div key={r} role="row" aria-rowindex={r + 2} className="row" style={{ top: (r + 1) * ROW_HEIGHT }}>
            <div role="rowheader" data-axis="ROW" data-index={r} className={`side${r >= box.top && r <= box.bottom ? " on" : ""}`}>{r + 1}</div>
            {cols.map((c) => (
              <CellView key={c} row={r} col={c} cell={book.cell(r, c)} selected={inBox(box, r, c)} active={r === active.row && c === active.col} />
            ))}
          </div>
        ))}
        {others.map((p, i) => (
          <div key={`${p.key} ${p.row} ${p.col}`} className={`other tone${i % 4}`} style={{ top: (p.row + 1) * ROW_HEIGHT, left: HEAD_WIDTH + p.col * COL_WIDTH }}><span>{p.name}</span></div>
        ))}
        {/* Toujours présent et sélectionné : il reçoit la frappe, les accents composés et le presse-papiers. */}
        <input ref={editor.ref} className={`editor${editor.editing ? " open" : ""}`} value={editor.value} aria-label={`Cellule ${boxName(editor.editing ? { top: editor.at.row, bottom: editor.at.row, left: editor.at.col, right: editor.at.col } : box)}${editor.editing ? "" : ` ${book.cell(active.row, active.col)?.text ?? "vide"}`}`}
          autoComplete="off" spellCheck={false} maxLength={2000} style={{ top: (editor.at.row + 1) * ROW_HEIGHT, left: HEAD_WIDTH + editor.at.col * COL_WIDTH, width: editor.editing ? Math.max(COL_WIDTH + 1, Math.min(560, editor.value.length * 9 + 30)) : COL_WIDTH + 1 }} {...editor.props} />
      </div>
    </div>
  );
}
