import { type CSSProperties, useEffect, useState } from "react";
import { api, type Booking, type Settings, type User } from "./api";
import { BookingDetails } from "./BookingDetails";
import { BookingForm } from "./BookingForm";
import { useLoad } from "./hooks";
import { addDays, firstFree, formatDate, formatTime, nowIn, quarters } from "./time";

const STEP = 30;

export function Planning({ user, settings, notify }: { user: User; settings: Settings; notify: (message: string) => void }) {
  const [now, setNow] = useState(() => nowIn(settings.timeZone));
  const [date, setDate] = useState(now.date);
  const [draft, setDraft] = useState<{ roomId: number; date: string; start: number }>();
  const [opened, setOpened] = useState<Booking>();
  const rooms = useLoad(async () => (await api.rooms()).rooms.filter((r) => r.active), "rooms");
  const day = useLoad(async () => (await api.bookings(date)).bookings, date);

  useEffect(() => {
    const timer = setInterval(() => setNow(nowIn(settings.timeZone)), 30_000);
    return () => clearInterval(timer);
  }, [settings.timeZone]);

  const lastDay = addDays(now.date, settings.horizonDays);
  const elapsed = date < now.date ? 1440 : date === now.date ? now.minutes : 0;
  const list = rooms.data ?? [];
  const bookings = day.data ?? [];
  const from = Math.floor(Math.min(...list.map((r) => r.opensAt), 480) / 60) * 60;
  const to = Math.ceil(Math.max(...list.map((r) => r.closesAt), 1080) / 60) * 60;
  const place = (start: number, end: number): CSSProperties => ({ gridRow: `${(start - from) / 15 + 1} / ${(end - from) / 15 + 1}` });
  const error = rooms.error ?? day.error;

  function openForm() {
    for (const room of list) {
      const busy = bookings.filter((b) => b.roomId === room.id);
      const start = firstFree(busy, Math.max(room.opensAt, elapsed), room.closesAt, 60);
      if (start !== null) return setDraft({ roomId: room.id, date, start });
    }
    // Rien de libre ce jour-là : on propose le lendemain.
    if (list[0]) setDraft({ roomId: list[0].id, date: addDays(date < now.date ? now.date : date, 1), start: list[0].opensAt });
  }

  return (
    <section>
      <header className="page-head">
        <h1>{formatDate(date)}</h1>
        <nav aria-label="Choix du jour" className="day-nav">
          <button aria-label="Jour précédent" onClick={() => setDate(addDays(date, -1))}>←</button>
          <button onClick={() => setDate(now.date)} disabled={date === now.date}>Aujourd'hui</button>
          <button aria-label="Jour suivant" disabled={date >= lastDay} onClick={() => setDate(addDays(date, 1))}>→</button>
          <input type="date" aria-label="Aller à une date" value={date} max={lastDay} onChange={(e) => e.target.value && setDate(e.target.value)} />
        </nav>
        <button className="primary" disabled={!rooms.data?.length || !day.data} onClick={openForm}>Réserver une salle</button>
      </header>

      {error && <p role="alert" className="error">{error}</p>}
      {rooms.data?.length === 0 && (
        <p className="empty">Aucune salle n'est ouverte à la réservation. {user.role === "admin" ? "Ajoutez-en une depuis l'onglet Salles." : "Contactez un administrateur."}</p>
      )}
      {list.length > 0 && (
        <div className="scroller" tabIndex={0} role="region" aria-label={`Planning du ${formatDate(date)}`} aria-busy={!day.data}>
          <div className="planning" style={{ "--rooms": list.length, "--rows": (to - from) / 15 } as CSSProperties}>
            <div className="hours" aria-hidden="true">
              <div className="room-head" />
              <div className="lane">
                {quarters(from, to - 60).filter((m) => m % 60 === 0).map((m) => <span key={m} style={place(m, m + 60)}>{formatTime(m)}</span>)}
              </div>
            </div>
            {list.map((room) => (
              <div key={room.id} className="room">
                <div className="room-head">
                  <h2>{room.name}</h2>
                  <p>{room.capacity} places{room.equipment.length > 0 && `, ${room.equipment.join(", ").toLowerCase()}`}</p>
                </div>
                <div className="lane">
                  {/* Raccourci à la souris ; au clavier, « Réserver une salle » offre le même choix. */}
                  {day.data && quarters(from, to - STEP).filter((m) => m % STEP === 0).map((m) => {
                    const free = m >= room.opensAt && m + STEP <= room.closesAt && m >= elapsed;
                    return (
                      <button
                        key={m}
                        className="slot"
                        style={place(m, m + STEP)}
                        tabIndex={-1}
                        disabled={!free}
                        aria-label={`Réserver ${room.name} à ${formatTime(m)}`}
                        onClick={() => setDraft({ roomId: room.id, date, start: m })}
                      />
                    );
                  })}
                  {bookings.filter((b) => b.roomId === room.id).map((b) => (
                    <button
                      key={b.id}
                      className={`booking${b.userId === user.id ? " mine" : ""}${b.end - b.start <= 30 ? " short" : ""}`}
                      style={place(b.start, b.end)}
                      onClick={() => setOpened(b)}
                      aria-label={`${b.title}, ${room.name}, de ${formatTime(b.start)} à ${formatTime(b.end)}, ${b.userName}`}
                    >
                      <strong>{b.title}</strong>
                      <span>{formatTime(b.start)}–{formatTime(b.end)} · {b.userName}</span>
                    </button>
                  ))}
                  {date === now.date && now.minutes > from && now.minutes < to && (
                    <div className="now" style={{ top: `${((now.minutes - from) / (to - from)) * 100}%` }} />
                  )}
                </div>
              </div>
            ))}
          </div>
        </div>
      )}

      {draft && (
        <BookingForm
          rooms={list}
          initial={draft}
          today={now.date}
          horizonDays={settings.horizonDays}
          onClose={() => {
            setDraft(undefined);
            void day.reload();
          }}
          onBooked={(created) => {
            setDraft(undefined);
            setDate(created[0]!.date);
            void day.reload();
            notify(created.length > 1 ? `${created.length} réservations confirmées.` : "Réservation confirmée.");
          }}
        />
      )}
      {opened && (
        <BookingDetails
          booking={opened}
          canCancel={(opened.userId === user.id || user.role === "admin") && new Date(opened.startsAt) > new Date()}
          onClose={() => setOpened(undefined)}
          onCancelled={(count) => {
            setOpened(undefined);
            void day.reload();
            notify(count > 1 ? `${count} réservations annulées.` : "Réservation annulée.");
          }}
        />
      )}
    </section>
  );
}
