import { useState } from "react";
import { api, type Room } from "./api";
import { messageOf, useLoad, useSubmit } from "./hooks";
import { Modal } from "./Modal";
import { formatTime, quarters } from "./time";

const BLANK = { name: "", capacity: 6, equipment: [] as string[], opensAt: 480, closesAt: 1200, active: true };

export function Rooms({ notify }: { notify: (message: string) => void }) {
  const { data, error, reload } = useLoad(async () => (await api.rooms()).rooms, "rooms-admin");
  const [edited, setEdited] = useState<Omit<Room, "id"> & { id?: number }>();
  return (
    <section>
      <header className="page-head">
        <h1>Salles</h1>
        <button className="primary" onClick={() => setEdited(BLANK)}>Ajouter une salle</button>
      </header>
      {error && <p role="alert" className="error">{error}</p>}
      {data?.length === 0 && <p className="empty">Ajoutez une première salle pour ouvrir les réservations.</p>}
      <ul className="list">
        {data?.map((r) => (
          <li key={r.id} className={r.active ? "" : "inactive"}>
            <div className="when"><strong>{r.name}</strong><span>{r.active ? `${formatTime(r.opensAt)}–${formatTime(r.closesAt)}` : "Fermée à la réservation"}</span></div>
            <div className="what"><strong>{r.capacity} places</strong><span>{r.equipment.join(", ") || "Sans équipement"}</span></div>
            <button onClick={() => setEdited(r)} aria-label={`Modifier ${r.name}`}>Modifier</button>
          </li>
        ))}
      </ul>
      {edited && (
        <RoomForm
          initial={edited}
          onClose={() => setEdited(undefined)}
          onSaved={() => {
            setEdited(undefined);
            void reload();
            notify("Salle enregistrée.");
          }}
        />
      )}
    </section>
  );
}

function RoomForm({ initial, onClose, onSaved }: { initial: Omit<Room, "id"> & { id?: number }; onClose: () => void; onSaved: () => void }) {
  const [room, setRoom] = useState(initial);
  const [equipment, setEquipment] = useState(initial.equipment.join(", "));
  const { busy, error, submit } = useSubmit();
  return (
    <Modal title={initial.id ? `Modifier ${initial.name}` : "Ajouter une salle"} onClose={onClose}>
      <form
        onSubmit={(e) => {
          e.preventDefault();
          const items = equipment.split(",").map((s) => s.trim()).filter(Boolean);
          void submit(async () => {
            await api.saveRoom({ ...room, equipment: items });
            onSaved();
          });
        }}
      >
        <label>Nom<input autoFocus required maxLength={60} value={room.name} onChange={(e) => setRoom({ ...room, name: e.target.value })} /></label>
        <label>Capacité<input type="number" required min={1} max={500} value={room.capacity || ""} onChange={(e) => setRoom({ ...room, capacity: Number(e.target.value) })} /></label>
        <label>Équipements<input value={equipment} onChange={(e) => setEquipment(e.target.value)} /><small>Séparés par des virgules</small></label>
        <div className="row">
          <label>Ouverture
            <select value={room.opensAt} onChange={(e) => setRoom({ ...room, opensAt: Number(e.target.value) })}>
              {quarters(240, 1410).map((m) => <option key={m} value={m}>{formatTime(m)}</option>)}
            </select>
          </label>
          <label>Fermeture
            <select value={room.closesAt} onChange={(e) => setRoom({ ...room, closesAt: Number(e.target.value) })}>
              {quarters(255, 1425).map((m) => <option key={m} value={m}>{formatTime(m)}</option>)}
            </select>
          </label>
        </div>
        <label className="check"><input type="checkbox" checked={room.active} onChange={(e) => setRoom({ ...room, active: e.target.checked })} />Ouverte à la réservation</label>
        {error !== undefined && <p role="alert" className="error">{messageOf(error)}</p>}
        <div className="actions">
          <button type="button" onClick={onClose}>Fermer</button>
          <button className="primary" disabled={busy}>Enregistrer</button>
        </div>
      </form>
    </Modal>
  );
}
