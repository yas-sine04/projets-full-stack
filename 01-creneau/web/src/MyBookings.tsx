import { useState } from "react";
import { api, type Booking } from "./api";
import { BookingDetails } from "./BookingDetails";
import { useLoad } from "./hooks";
import { formatDate, formatTime } from "./time";

export function MyBookings({ notify }: { notify: (message: string) => void }) {
  const { data, error, reload } = useLoad(async () => (await api.mine()).bookings, "mine");
  const [opened, setOpened] = useState<Booking>();
  return (
    <section>
      <header className="page-head"><h1>Mes réservations</h1></header>
      {error && <p role="alert" className="error">{error}</p>}
      {data?.length === 0 && <p className="empty">Vous n'avez aucune réservation à venir. <a href="#/">Voir le planning</a></p>}
      <ul className="list">
        {data?.map((b) => (
          <li key={b.id}>
            <div className="when"><strong>{formatDate(b.date)}</strong><span>{formatTime(b.start)}–{formatTime(b.end)}</span></div>
            <div className="what"><strong>{b.title}</strong><span>{b.roomName}{b.seriesId && ", chaque semaine"}</span></div>
            {new Date(b.startsAt) > new Date() ? (
              <button onClick={() => setOpened(b)} aria-label={`Annuler ${b.title} du ${formatDate(b.date)}`}>Annuler</button>
            ) : <span>En cours</span>}
          </li>
        ))}
      </ul>
      {opened && (
        <BookingDetails
          booking={opened}
          canCancel
          onClose={() => setOpened(undefined)}
          onCancelled={(count) => {
            setOpened(undefined);
            void reload();
            notify(count > 1 ? `${count} réservations annulées.` : "Réservation annulée.");
          }}
        />
      )}
    </section>
  );
}
