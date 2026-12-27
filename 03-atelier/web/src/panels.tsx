import { type FormEvent, useEffect, useState } from "react";
import { type Activity, api, type Board, type Column, messageOf, type Role, type writes } from "./api";
import { describe, ROLE_LABELS } from "./describe";
import { Avatar, Modal, useSubmit } from "./ui";
import type { Write } from "./useBoard";

interface Base { board: Board; actions: ReturnType<typeof writes>; write: Write; onClose: () => void }

export function ColumnDialog({ board, column, actions, write, onClose }: Base & { column: Column }) {
  const [name, setName] = useState(column.name);
  const { busy, error, submit } = useSubmit();
  const index = board.columns.findIndex((c) => c.id === column.id);
  const move = (to: number) => submit(() => write(() => actions.moveColumn(column.id, to), { type: "column.moved", data: { columnId: column.id, index: to } }));
  return (
    <Modal title="Modifier la colonne" onClose={onClose}>
      <form onSubmit={(e: FormEvent) => {
        e.preventDefault();
        void submit(async () => {
          if (name !== column.name) await write(() => actions.renameColumn(column.id, name));
          onClose();
        });
      }}>
        <label>Nom<input autoFocus required maxLength={80} value={name} onChange={(e) => setName(e.target.value)} /></label>
        <div className="actions start">
          <button type="button" disabled={busy || index <= 0} onClick={() => move(index - 1)}>Déplacer à gauche</button>
          <button type="button" disabled={busy || index === board.columns.length - 1} onClick={() => move(index + 1)}>Déplacer à droite</button>
        </div>
        {error && <p role="alert" className="error">{error}</p>}
        <div className="actions">
          <button type="button" className="danger left" disabled={busy} onClick={() => submit(async () => { await write(() => actions.deleteColumn(column.id)); onClose(); })}>Supprimer</button>
          <button type="button" onClick={onClose}>Fermer</button>
          <button className="primary" disabled={busy}>Enregistrer</button>
        </div>
      </form>
    </Modal>
  );
}

export function MembersDialog({ board, me, actions, write, onClose }: Base & { me: number }) {
  const [email, setEmail] = useState("");
  const [role, setRole] = useState<Role>("editor");
  const { busy, error, submit } = useSubmit();
  const isOwner = board.members.find((m) => m.userId === me)?.role === "owner";
  const roles = Object.entries(ROLE_LABELS).map(([value, label]) => <option key={value} value={value}>{label}</option>);
  return (
    <Modal title="Membres" onClose={onClose}>
      <ul className="members">
        {board.members.map((m) => (
          <li key={m.userId}>
            <Avatar name={m.name} />
            <div><strong>{m.name}</strong><span>{m.email}</span></div>
            {isOwner ? (
              <select aria-label={`Rôle de ${m.name}`} value={m.role} disabled={busy} onChange={(e) => submit(() => write(() => actions.setRole(m.userId, e.target.value as Role)))}>{roles}</select>
            ) : <span>{ROLE_LABELS[m.role]}</span>}
            {(isOwner || m.userId === me) && (
              <button className="danger" disabled={busy} onClick={() => submit(() => write(() => actions.removeMember(m.userId)))}>
                {m.userId === me ? "Quitter" : "Retirer"}
              </button>
            )}
          </li>
        ))}
      </ul>
      {error && <p role="alert" className="error">{error}</p>}
      {isOwner && (
        <form className="invite" onSubmit={async (e: FormEvent) => {
          e.preventDefault();
          if (await submit(() => write(() => actions.invite(email, role)))) setEmail("");
        }}>
          <label>Inviter un compte existant<input type="email" required placeholder="adresse@exemple.fr" value={email} onChange={(e) => setEmail(e.target.value)} /></label>
          <label>Rôle<select value={role} onChange={(e) => setRole(e.target.value as Role)}>{roles}</select></label>
          <button className="primary" disabled={busy}>Inviter</button>
        </form>
      )}
      <div className="actions"><button onClick={onClose}>Fermer</button></div>
    </Modal>
  );
}

export function SettingsDialog({ board, actions, write, onClose, onDeleted }: Base & { onDeleted: () => void }) {
  const [name, setName] = useState(board.name);
  const [typed, setTyped] = useState("");
  const { busy, error, submit } = useSubmit();
  return (
    <Modal title="Réglages du tableau" onClose={onClose}>
      <form onSubmit={(e: FormEvent) => {
        e.preventDefault();
        void submit(async () => { if (name !== board.name) await write(() => actions.rename(name)); onClose(); });
      }}>
        <label>Nom<input required maxLength={80} value={name} onChange={(e) => setName(e.target.value)} /></label>
        {error && <p role="alert" className="error">{error}</p>}
        <div className="actions"><button type="button" onClick={onClose}>Fermer</button><button className="primary" disabled={busy}>Enregistrer</button></div>
      </form>
      <form className="zone" onSubmit={(e) => { e.preventDefault(); void submit(async () => { await api.deleteBoard(board.id); onDeleted(); }); }}>
        <label>Pour supprimer définitivement ce tableau, saisissez son nom<input value={typed} onChange={(e) => setTyped(e.target.value)} /></label>
        <div className="actions"><button className="danger" disabled={busy || typed !== board.name}>Supprimer le tableau</button></div>
      </form>
    </Modal>
  );
}

export function ActivityPanel({ board, onClose }: { board: Board; onClose: () => void }) {
  const [items, setItems] = useState<Activity[]>([]);
  const [error, setError] = useState("");
  const [more, setMore] = useState(true);

  useEffect(() => {
    let current = true;
    api.activity(board.id).then(
      (page) => {
        if (!current) return;
        // On complète par le haut sans perdre les pages plus anciennes déjà chargées.
        setItems((old) => {
          const last = page.at(-1)?.seq ?? 0;
          const overlaps = (old[0]?.seq ?? 0) >= last - 1;
          return overlaps ? [...page, ...old.filter((o) => o.seq < last)] : page;
        });
        setError("");
      },
      (e) => current && setError(messageOf(e)),
    );
    return () => { current = false; };
  }, [board.id, board.seq]);

  async function loadMore() {
    try {
      const page = await api.activity(board.id, items.at(-1)!.seq);
      setItems((old) => [...old, ...page.filter((p) => p.seq < old.at(-1)!.seq)]);
      setMore(page.length > 0);
    } catch (e) {
      setError(messageOf(e));
    }
  }

  return (
    <aside aria-label="Activité">
      <header><h2>Activité</h2><button className="quiet" onClick={onClose}>Fermer</button></header>
      {error && <p role="alert" className="error">{error}</p>}
      {items.length === 0 && !error && <p className="hint">Aucune activité pour l'instant.</p>}
      <ol>
        {items.map((a) => (
          <li key={a.seq}>
            <p><strong>{a.actor}</strong> {describe(a)}</p>
            <time dateTime={a.at}>{new Date(a.at).toLocaleString("fr-FR", { day: "numeric", month: "short", hour: "2-digit", minute: "2-digit" })}</time>
          </li>
        ))}
      </ol>
      {more && (items.at(-1)?.seq ?? 1) > 1 && <button onClick={loadMore}>Voir plus ancien</button>}
    </aside>
  );
}
