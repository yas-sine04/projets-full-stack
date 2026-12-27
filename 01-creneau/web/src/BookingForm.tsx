import { useState } from "react";
import { api, ApiError, type Booking, type BookingInput, type Room } from "./api";
import { messageOf, useSubmit } from "./hooks";
import { Modal } from "./Modal";
import { addDays, formatDate, formatTime, quarters } from "./time";

interface Props {
  rooms: Room[];
  initial: { roomId: number; date: string; start: number };
  today: string;
  horizonDays: number;
  onClose: () => void;
  onBooked: (bookings: Booking[]) => void;
}

const MAX_DURATION = 240;

export function BookingForm({ rooms, initial, today, horizonDays, onClose, onBooked }: Props) {
  const [form, setForm] = useState<BookingInput>(() => {
    const { closesAt } = rooms.find((r) => r.id === initial.roomId)!;
    return { ...initial, title: "", end: Math.min(initial.start + 60, closesAt), weeks: 1 };
  });
  const { busy, error, submit } = useSubmit();
  const room = rooms.find((r) => r.id === form.roomId)!;

  // Changer de salle ou de début peut rendre les horaires invalides : on les ramène dans les bornes.
  function update(patch: Partial<BookingInput>) {
    const next = { ...form, ...patch };
    const { opensAt, closesAt } = rooms.find((r) => r.id === next.roomId)!;
    const duration = patch.end === undefined ? form.end - form.start : next.end - next.start;
    next.start = Math.min(Math.max(next.start, opensAt), closesAt - 15);
    next.end = Math.min(next.start + Math.min(Math.max(duration, 15), MAX_DURATION), closesAt);
    setForm(next);
  }

  const conflicts =
    error instanceof ApiError && error.code === "SLOT_TAKEN" && Array.isArray(error.details)
      ? (error.details as { date: string; start: number; end: number }[])
      : [];

  return (
    <Modal title="Réserver une salle" onClose={onClose}>
      <form
        onSubmit={(e) => {
          e.preventDefault();
          void submit(async () => onBooked((await api.book(form)).bookings));
        }}
      >
        <label>
          Objet
          <input autoFocus required maxLength={120} value={form.title} onChange={(e) => update({ title: e.target.value })} />
        </label>
        <label>
          Salle
          <select value={form.roomId} onChange={(e) => update({ roomId: Number(e.target.value) })}>
            {rooms.map((r) => (
              <option key={r.id} value={r.id}>{r.name} ({r.capacity} places)</option>
            ))}
          </select>
        </label>
        <label>
          Date
          <input
            type="date"
            required
            min={today}
            max={addDays(today, horizonDays)}
            value={form.date}
            onChange={(e) => update({ date: e.target.value })}
          />
        </label>
        <div className="row">
          <label>
            Début
            <select value={form.start} onChange={(e) => update({ start: Number(e.target.value) })}>
              {quarters(room.opensAt, room.closesAt - 15).map((m) => <option key={m} value={m}>{formatTime(m)}</option>)}
            </select>
          </label>
          <label>
            Fin
            <select value={form.end} onChange={(e) => update({ end: Number(e.target.value) })}>
              {quarters(form.start + 15, Math.min(form.start + MAX_DURATION, room.closesAt)).map((m) => (
                <option key={m} value={m}>{formatTime(m)}</option>
              ))}
            </select>
          </label>
        </div>
        <label>
          Répétition
          <select value={form.weeks} onChange={(e) => update({ weeks: Number(e.target.value) })}>
            <option value={1}>Une seule fois</option>
            {Array.from({ length: 11 }, (_, i) => i + 2).map((n) => (
              <option key={n} value={n}>Chaque semaine, {n} fois</option>
            ))}
          </select>
        </label>
        {error !== undefined && (
          <div role="alert" className="error">
            {messageOf(error)}
            {conflicts.length > 0 && (
              <ul>
                {conflicts.map((c) => (
                  <li key={`${c.date}${c.start}`}>{formatDate(c.date)}, occupée de {formatTime(c.start)} à {formatTime(c.end)}</li>
                ))}
              </ul>
            )}
          </div>
        )}
        <div className="actions">
          <button type="button" onClick={onClose}>Fermer</button>
          <button className="primary" disabled={busy}>Réserver</button>
        </div>
      </form>
    </Modal>
  );
}
