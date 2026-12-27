import { type DragEvent, type KeyboardEvent, useRef, useState } from "react";
import type { Board, Card, Column } from "./api";
import { Avatar, formatDay, QuickAdd, today } from "./ui";

export const CARD_MIME = "application/x-atelier-card";

interface Props {
  board: Board;
  column: Column;
  cards: Card[];
  /** Position réelle de chaque carte affichée, même quand un filtre en masque. */
  indexOf: (card: Card) => number;
  filtered: boolean;
  canEdit: boolean;
  onOpen: (card: Card) => void;
  onMove: (cardId: number, columnId: number, index: number) => void;
  onAdd: (title: string) => Promise<unknown>;
  onEditColumn: () => void;
}

export function ColumnView({ board, column, cards, indexOf, filtered, canEdit, onOpen, onMove, onAdd, onEditColumn }: Props) {
  const list = useRef<HTMLOListElement>(null);
  const [drop, setDrop] = useState<number | null>(null);
  const day = today();

  /** Rang d'insertion parmi les cartes affichées, selon la hauteur du pointeur. */
  function slotAt(e: DragEvent): number {
    const items = [...list.current!.querySelectorAll<HTMLElement>("[data-card]")];
    const at = items.findIndex((el) => {
      const box = el.getBoundingClientRect();
      return e.clientY < box.top + box.height / 2;
    });
    return at === -1 ? items.length : at;
  }

  function dropped(e: DragEvent) {
    e.preventDefault();
    const slot = slotAt(e);
    setDrop(null);
    const id = Number(e.dataTransfer.getData(CARD_MIME));
    const moved = board.cards.find((c) => c.id === id);
    if (!moved) return;
    const all = board.cards.filter((c) => c.columnId === column.id);
    const next = cards[slot];
    let index = next ? indexOf(next) : cards.length ? indexOf(cards.at(-1)!) + 1 : all.length;
    // Le serveur compte les positions une fois la carte retirée de sa place d'origine.
    if (moved.columnId === column.id) {
      const from = indexOf(moved);
      if (from < index) index--;
      if (from === index) return;
    }
    onMove(id, column.id, index);
  }

  function keyboard(e: KeyboardEvent, card: Card) {
    if (!canEdit || !e.altKey) return;
    const index = indexOf(card);
    const place = board.columns.findIndex((c) => c.id === column.id);
    const side = board.columns[place + (e.key === "ArrowRight" ? 1 : e.key === "ArrowLeft" ? -1 : 0)];
    const size = board.cards.filter((c) => c.columnId === column.id).length;
    if (e.key === "ArrowUp" && index > 0) onMove(card.id, column.id, index - 1);
    else if (e.key === "ArrowDown" && index < size - 1) onMove(card.id, column.id, index + 1);
    else if (side && side.id !== column.id) onMove(card.id, side.id, 0);
    else if (!e.key.startsWith("Arrow")) return;
    e.preventDefault();
  }

  return (
    <section
      className={`column${drop !== null ? " over" : ""}`}
      aria-label={column.name}
      onDragOver={(e) => {
        if (!canEdit || !e.dataTransfer.types.includes(CARD_MIME)) return;
        e.preventDefault();
        setDrop(slotAt(e));
      }}
      onDragLeave={(e) => !e.currentTarget.contains(e.relatedTarget as Node | null) && setDrop(null)}
      onDrop={canEdit ? dropped : undefined}
    >
      <header>
        <h2>{column.name}</h2>
        <span className="count" aria-label={`${cards.length} cartes`}>{cards.length}</span>
        {canEdit && <button className="quiet" aria-label={`Modifier la colonne ${column.name}`} onClick={onEditColumn}>Modifier</button>}
      </header>
      <ol ref={list}>
        {cards.map((card, i) => {
          const assignee = board.members.find((m) => m.userId === card.assigneeId);
          return (
            <li key={card.id} data-card={card.id} className={drop === i ? "before" : drop === cards.length && i === cards.length - 1 ? "after" : undefined}>
              <button
                className="card"
                draggable={canEdit}
                aria-keyshortcuts={canEdit ? "Alt+ArrowUp Alt+ArrowDown Alt+ArrowLeft Alt+ArrowRight" : undefined}
                onDragStart={(e) => {
                  e.dataTransfer.setData(CARD_MIME, String(card.id));
                  e.dataTransfer.effectAllowed = "move";
                }}
                onClick={() => onOpen(card)}
                onKeyDown={(e) => keyboard(e, card)}
              >
                <span className="title">{card.title}</span>
                {(card.dueOn || assignee || card.description) && (
                  <span className="meta">
                    {card.dueOn && <span className={card.dueOn < day ? "due late" : "due"}>{card.dueOn < day ? "En retard, " : ""}{formatDay(card.dueOn)}</span>}
                    {card.description && <span>Description</span>}
                    {assignee && <Avatar name={assignee.name} />}
                  </span>
                )}
              </button>
            </li>
          );
        })}
      </ol>
      {cards.length === 0 && <p className="hint">{filtered ? "Aucune carte ne correspond." : "Aucune carte."}</p>}
      {canEdit && <QuickAdd label="Ajouter une carte" action="Ajouter" maxLength={200} onAdd={onAdd} />}
    </section>
  );
}
