import { useMemo, useState } from "react";
import { type Card, messageOf, type User, writes } from "./api";
import { CardDialog } from "./CardDialog";
import { ColumnView } from "./ColumnView";
import { ActivityPanel, ColumnDialog, MembersDialog, SettingsDialog } from "./panels";
import { Avatar, QuickAdd } from "./ui";
import { useBoard } from "./useBoard";

type Dialog = { kind: "card" | "column"; id: number } | { kind: "members" | "settings" };

export function BoardPage({ id, user }: { id: number; user: User }) {
  const { board, gone, online, error, write } = useBoard(id);
  const actions = useMemo(() => writes(id), [id]);
  const [dialog, setDialog] = useState<Dialog>();
  const [activity, setActivity] = useState(false);
  const [search, setSearch] = useState("");
  const [mine, setMine] = useState(false);
  const [problem, setProblem] = useState("");
  const [announcement, setAnnouncement] = useState("");

  if (gone) return <main className="page"><h1>Tableau inaccessible</h1><p>Il a été supprimé, ou vous n'en êtes pas membre.</p><p><a href="#/">Mes tableaux</a></p></main>;
  if (!board) return <main className="page">{error && <p role="alert" className="error">{error}</p>}</main>;

  const role = board.members.find((m) => m.userId === user.id)?.role;
  const canEdit = role === "owner" || role === "editor";
  const close = () => setDialog(undefined);
  const needle = search.trim().toLocaleLowerCase("fr");
  const matches = (c: Card) =>
    (!mine || c.assigneeId === user.id) && (!needle || `${c.title}\n${c.description}`.toLocaleLowerCase("fr").includes(needle));

  function move(cardId: number, columnId: number, index: number) {
    setProblem("");
    const title = board!.cards.find((c) => c.id === cardId)?.title;
    const column = board!.columns.find((c) => c.id === columnId)?.name;
    write(() => actions.moveCard(cardId, columnId, index), { type: "card.moved", data: { cardId, columnId, index } }).then(
      () => setAnnouncement(`${title} : ${column}, position ${index + 1}`),
      (e) => setProblem(`Déplacement annulé. ${messageOf(e)}`),
    );
    // La carte peut changer de colonne, donc d'élément : on lui rend le focus après l'affichage.
    if (document.activeElement?.closest("[data-card]")) {
      requestAnimationFrame(() => document.querySelector<HTMLElement>(`[data-card="${cardId}"] button`)?.focus());
    }
  }

  const openCard = dialog?.kind === "card" ? board.cards.find((c) => c.id === dialog.id) : undefined;
  const openColumn = dialog?.kind === "column" ? board.columns.find((c) => c.id === dialog.id) : undefined;

  return (
    <main className="board">
      <header className="board-head">
        <h1>{board.name}</h1>
        <input type="search" aria-label="Rechercher une carte" placeholder="Rechercher une carte" value={search} onChange={(e) => setSearch(e.target.value)} />
        <button aria-pressed={mine} onClick={() => setMine(!mine)}>Mes cartes</button>
        <button className="people" aria-label={`Membres (${board.members.length})`} onClick={() => setDialog({ kind: "members" })}>
          {board.members.slice(0, 4).map((m) => <Avatar key={m.userId} name={m.name} />)}
          <span>Membres</span>
        </button>
        <button aria-pressed={activity} onClick={() => setActivity(!activity)}>Activité</button>
        {role === "owner" && <button onClick={() => setDialog({ kind: "settings" })}>Réglages</button>}
      </header>
      {!online && <p role="status" className="banner">Connexion interrompue. Les changements des autres arriveront à la reconnexion.</p>}
      {problem && <p role="alert" className="error">{problem}</p>}
      <p className="sr" aria-live="polite">{announcement}</p>

      <div className="workspace">
        <div className="columns">
          {board.columns.map((column) => {
            const all = board.cards.filter((c) => c.columnId === column.id);
            return (
              <ColumnView
                key={column.id}
                board={board}
                column={column}
                cards={all.filter(matches)}
                indexOf={(card) => all.findIndex((c) => c.id === card.id)}
                filtered={mine || needle !== ""}
                canEdit={canEdit}
                onOpen={(card) => setDialog({ kind: "card", id: card.id })}
                onMove={move}
                onAdd={(title) => write(() => actions.addCard(column.id, title))}
                onEditColumn={() => setDialog({ kind: "column", id: column.id })}
              />
            );
          })}
          {canEdit && <div className="column new"><QuickAdd label="Ajouter une colonne" action="Ajouter" maxLength={80} onAdd={(name) => write(() => actions.addColumn(name))} /></div>}
        </div>
        {activity && <ActivityPanel board={board} onClose={() => setActivity(false)} />}
      </div>

      {openCard && (
        <CardDialog
          key={openCard.id}
          board={board}
          card={openCard}
          canEdit={canEdit}
          actions={actions}
          write={write}
          onMove={(columnId) => move(openCard.id, columnId, board.cards.filter((c) => c.columnId === columnId).length)}
          onClose={close}
        />
      )}
      {openColumn && <ColumnDialog key={openColumn.id} board={board} column={openColumn} actions={actions} write={write} onClose={close} />}
      {dialog?.kind === "members" && <MembersDialog board={board} me={user.id} actions={actions} write={write} onClose={close} />}
      {dialog?.kind === "settings" && <SettingsDialog board={board} actions={actions} write={write} onClose={close} onDeleted={() => { location.hash = "#/"; }} />}
    </main>
  );
}
