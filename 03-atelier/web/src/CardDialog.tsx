import { type FormEvent, useState } from "react";
import { ApiError, type Board, type Card, type CardPatch, type writes } from "./api";
import { conflicts, diff } from "./sync";
import { formatDay, Modal, useSubmit } from "./ui";
import type { Write } from "./useBoard";

interface Props {
  board: Board;
  card: Card;
  canEdit: boolean;
  actions: ReturnType<typeof writes>;
  write: Write;
  onMove: (columnId: number) => void;
  onClose: () => void;
}
const LABELS: Record<keyof CardPatch, string> = { title: "Titre", description: "Description", assigneeId: "Responsable", dueOn: "Échéance" };

export function CardDialog({ board, card, canEdit, actions, write, onMove, onClose }: Props) {
  // Version de départ de la saisie : elle ne suit pas les mises à jour reçues en direct, sinon on ne verrait plus les conflits.
  const [base, setBase] = useState(card);
  const [form, setForm] = useState(card);
  const [theirs, setTheirs] = useState<Card>();
  const [confirming, setConfirming] = useState(false);
  const { busy, error, submit } = useSubmit();
  const set = (patch: CardPatch) => setForm({ ...form, ...patch });
  const memberName = (id: number | null) => board.members.find((m) => m.userId === id)?.name ?? "Personne";
  const show = (field: keyof CardPatch, c: Card) =>
    field === "assigneeId" ? memberName(c.assigneeId) : field === "dueOn" ? (c.dueOn ? formatDay(c.dueOn) : "Aucune") : c[field] || "Vide";

  const send = (version: number, patch: CardPatch) => write(() => actions.updateCard(card.id, version, patch));

  async function save(e: FormEvent) {
    e.preventDefault();
    const mine = diff(base, form);
    if (Object.keys(mine).length === 0) return onClose();
    const done = await submit(async () => {
      let version = base.version;
      // Quelques essais suffisent : chacun repart de la dernière version connue du serveur.
      for (let attempt = 0; ; attempt++) {
        try {
          await send(version, mine);
          return onClose();
        } catch (err) {
          if (!(err instanceof ApiError && err.code === "VERSION_CONFLICT") || attempt === 3) throw err;
          const current = err.details as Card;
          if (conflicts(base, mine, current).length > 0) return setTheirs(current);
          version = current.version; // l'autre personne a touché à d'autres champs : les deux éditions se cumulent
        }
      }
    });
    return done;
  }

  if (theirs) {
    const mine = diff(base, form);
    return (
      <Modal title="Cette carte a changé entre-temps" onClose={onClose}>
        <p>Quelqu'un a modifié les mêmes champs pendant votre saisie.</p>
        <table>
          <thead><tr><th>Champ</th><th>Votre version</th><th>Version actuelle</th></tr></thead>
          <tbody>
            {conflicts(base, mine, theirs).map((f) => (
              <tr key={f}><th scope="row">{LABELS[f]}</th><td>{show(f, form)}</td><td>{show(f, theirs)}</td></tr>
            ))}
          </tbody>
        </table>
        {error && <p role="alert" className="error">{error}</p>}
        <div className="actions">
          <button
            onClick={() => {
              setBase(theirs);
              // On garde nos champs sans conflit, et la version actuelle pour les autres.
              const lost = conflicts(base, mine, theirs);
              setForm({ ...theirs, ...Object.fromEntries(Object.entries(mine).filter(([f]) => !lost.includes(f as keyof CardPatch))) });
              setTheirs(undefined);
            }}
          >Reprendre la version actuelle</button>
          <button
            className="primary"
            disabled={busy}
            onClick={() => submit(async () => {
              try {
                await send(theirs.version, mine);
                onClose();
              } catch (err) {
                if (err instanceof ApiError && err.code === "VERSION_CONFLICT") setTheirs(err.details as Card);
                throw err;
              }
            })}
          >Garder ma version</button>
        </div>
      </Modal>
    );
  }

  return (
    <Modal title={canEdit ? "Modifier la carte" : card.title} onClose={onClose}>
      <form onSubmit={save}>
        <fieldset disabled={!canEdit}>
          {canEdit && <label>Titre<input autoFocus required maxLength={200} value={form.title} onChange={(e) => set({ title: e.target.value })} /></label>}
          <label>Description<textarea rows={5} maxLength={5000} value={form.description} onChange={(e) => set({ description: e.target.value })} /></label>
          <div className="row">
            <label>Responsable
              <select value={form.assigneeId ?? ""} onChange={(e) => set({ assigneeId: e.target.value ? Number(e.target.value) : null })}>
                <option value="">Personne</option>
                {board.members.map((m) => <option key={m.userId} value={m.userId}>{m.name}</option>)}
              </select>
            </label>
            <label>Échéance<input type="date" value={form.dueOn ?? ""} onChange={(e) => set({ dueOn: e.target.value || null })} /></label>
          </div>
          <label>Colonne
            <select value={card.columnId} onChange={(e) => onMove(Number(e.target.value))}>
              {board.columns.map((c) => <option key={c.id} value={c.id}>{c.name}</option>)}
            </select>
          </label>
        </fieldset>
        {error && <p role="alert" className="error">{error}</p>}
        <div className="actions">
          {canEdit && (confirming ? (
            <button type="button" className="danger left" disabled={busy} onClick={() => submit(async () => {
              await write(() => actions.deleteCard(card.id), { type: "card.deleted", data: { cardId: card.id } });
              onClose();
            })}>Confirmer la suppression</button>
          ) : <button type="button" className="danger left" onClick={() => setConfirming(true)}>Supprimer</button>)}
          <button type="button" onClick={onClose}>Fermer</button>
          {canEdit && <button className="primary" disabled={busy}>Enregistrer</button>}
        </div>
      </form>
    </Modal>
  );
}
