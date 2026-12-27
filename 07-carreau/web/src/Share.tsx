import { useCallback, useEffect, useState } from "react";
import { api, type Member } from "./api";
import { Dialog, ErrorText, useAction } from "./ui";

const ROLES = { OWNER: "Propriétaire", EDITOR: "Peut modifier", VIEWER: "Peut lire" };

export function Share({ id, onClose }: { id: number; onClose: () => void }) {
  const [members, setMembers] = useState<Member[]>([]);
  const [role, setRole] = useState<"EDITOR" | "VIEWER">("EDITOR");
  const [link, setLink] = useState("");
  const { busy, error, run } = useAction();
  const load = useCallback(async () => setMembers(await api.members(id)), [id]);
  useEffect(() => void run(load), [run, load]);
  return (
    <Dialog title="Partager le classeur" onClose={onClose}>
      <form className="inline" onSubmit={(e) => { e.preventDefault(); void run(async () => setLink(`${location.origin}/#/partage/${(await api.share(id, role)).token}`)); }}>
        <label>Le lien permet de
          <select value={role} onChange={(e) => { setRole(e.target.value as typeof role); setLink(""); }}><option value="EDITOR">modifier</option><option value="VIEWER">lire seulement</option></select>
        </label>
        <button className="primary" disabled={busy}>Créer un lien</button>
      </form>
      {link ? (
        <div className="callout">
          <label>Lien à transmettre<input readOnly value={link} onFocus={(e) => e.target.select()} /></label>
          <small>Il remplace le lien précédent de même type et ne sera plus affiché.</small>
        </div>
      ) : <p className="hint">Toute personne connectée qui ouvre le lien rejoint le classeur.</p>}
      <ErrorText error={error} />
      <h3>Accès</h3>
      <ul className="members">
        {members.map((m) => (
          <li key={m.id}>
            <span><strong>{m.name}</strong> <small>{m.email}</small></span>
            <span>{ROLES[m.role]}</span>
            {m.role !== "OWNER" && <button disabled={busy} aria-label={`Retirer ${m.name}`} onClick={() => void run(async () => { await api.removeMember(id, m.id); setLink(""); await load(); })}>Retirer</button>}
          </li>
        ))}
      </ul>
      {members.length > 1 && <p className="hint">Retirer quelqu'un annule aussi les liens déjà transmis.</p>}
    </Dialog>
  );
}
