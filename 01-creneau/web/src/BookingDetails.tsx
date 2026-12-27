import { api, type Booking } from "./api";
import { messageOf, useSubmit } from "./hooks";
import { Modal } from "./Modal";
import { formatDate, formatTime } from "./time";

interface Props {
  booking: Booking;
  canCancel: boolean;
  onClose: () => void;
  onCancelled: (count: number) => void;
}

export function BookingDetails({ booking: b, canCancel, onClose, onCancelled }: Props) {
  const { busy, error, submit } = useSubmit();
  const cancel = (scope: "one" | "series") => submit(async () => onCancelled((await api.cancel(b.id, scope)).cancelled));
  return (
    <Modal title={b.title} onClose={onClose}>
      <p>
        {b.roomName}, {formatDate(b.date)} de {formatTime(b.start)} à {formatTime(b.end)}
        <br />
        Réservée par {b.userName}
        {b.seriesId && <><br />Réservation hebdomadaire</>}
      </p>
      {error !== undefined && <p role="alert" className="error">{messageOf(error)}</p>}
      <div className="actions">
        <button onClick={onClose}>Fermer</button>
        {canCancel && b.seriesId && <button className="danger" disabled={busy} onClick={() => cancel("series")}>Annuler la série</button>}
        {canCancel && <button className="danger" disabled={busy} onClick={() => cancel("one")}>Annuler la réservation</button>}
      </div>
    </Modal>
  );
}
