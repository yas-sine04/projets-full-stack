import { randomUUID } from "node:crypto";
import type { User } from "./auth.js";
import type { Config } from "./config.js";
import { type Db, type Queryable, transaction, violatedConstraint } from "./db.js";
import { AppError, notFound } from "./errors.js";

export interface Booking {
  id: number;
  roomId: number;
  roomName: string;
  userId: number;
  userName: string;
  seriesId: string | null;
  title: string;
  /** Date et heures locales, dans le fuseau de l'établissement. */
  date: string;
  start: number;
  end: number;
  startsAt: Date;
}

export interface BookingInput {
  roomId: number;
  title: string;
  date: string;
  start: number;
  end: number;
  /** Nombre d'occurrences hebdomadaires, 1 pour une réservation simple. */
  weeks: number;
}

const MIN_MINUTES = 15;
const MAX_MINUTES = 4 * 60;

type Rules = Pick<Config, "timeZone" | "maxUpcomingBookings" | "horizonDays">;

const select = (where: string, order = "lower(b.during), r.name") => `
  SELECT b.id, b.room_id AS "roomId", r.name AS "roomName", b.user_id AS "userId", u.name AS "userName",
         b.series_id AS "seriesId", b.title, lower(b.during) AS "startsAt",
         to_char(lower(b.during) AT TIME ZONE $1, 'YYYY-MM-DD') AS date,
         (extract(epoch FROM (lower(b.during) AT TIME ZONE $1)::time) / 60)::int AS start,
         (extract(epoch FROM (upper(b.during) AT TIME ZONE $1)::time) / 60)::int AS end
  FROM bookings b JOIN rooms r ON r.id = b.room_id JOIN users u ON u.id = b.user_id
  WHERE b.cancelled_at IS NULL AND ${where} ORDER BY ${order}`;

export const formatTime = (m: number) => `${String(Math.floor(m / 60)).padStart(2, "0")}:${String(m % 60).padStart(2, "0")}`;

export async function bookingsOn(db: Queryable, timeZone: string, date: string): Promise<Booking[]> {
  const { rows } = await db.query<Booking>(
    select("b.during && tstzrange($2::date::timestamp AT TIME ZONE $1, ($2::date + 1)::timestamp AT TIME ZONE $1)"),
    [timeZone, date],
  );
  return rows;
}

export async function upcomingBookings(db: Queryable, timeZone: string, userId: number): Promise<Booking[]> {
  const { rows } = await db.query<Booking>(select("b.user_id = $2 AND upper(b.during) > now()"), [timeZone, userId]);
  return rows;
}

export async function createBookings(db: Db, rules: Rules, user: User, input: BookingInput): Promise<Booking[]> {
  const { timeZone } = rules;
  const duration = input.end - input.start;
  if (duration < MIN_MINUTES || duration > MAX_MINUTES) {
    throw new AppError(422, "BAD_DURATION", "Une réservation dure entre 15 minutes et 4 heures.");
  }

  return transaction(db, async (tx) => {
    // Verrous toujours pris dans l'ordre utilisateur puis salle, donc sans interblocage :
    // le premier rend le quota exact, le second met en file les demandes sur une même salle.
    await tx.query("SELECT 1 FROM users WHERE id = $1 FOR NO KEY UPDATE", [user.id]);
    const { rows: rooms } = await tx.query<{ opens_at: number; closes_at: number; active: boolean }>(
      "SELECT opens_at, closes_at, active FROM rooms WHERE id = $1 FOR NO KEY UPDATE",
      [input.roomId],
    );
    const room = rooms[0];
    if (!room?.active) throw notFound("Salle");
    if (input.start < room.opens_at || input.end > room.closes_at) {
      throw new AppError(422, "OUTSIDE_HOURS", `Cette salle est ouverte de ${formatTime(room.opens_at)} à ${formatTime(room.closes_at)}.`);
    }

    // PostgreSQL convertit chaque occurrence depuis l'heure locale : « 10 h » reste 10 h après un changement d'heure.
    const { rows: slots } = await tx.query<{ date: string; during: string; past: boolean; too_far: boolean }>(
      `SELECT to_char(day, 'YYYY-MM-DD') AS date, during::text,
              lower(during) <= clock_timestamp() AS past,
              day > (now() AT TIME ZONE $1)::date + $6::int AS too_far
       FROM (SELECT $2::date + 7 * i AS day FROM generate_series(0, $5::int - 1) i) d,
       LATERAL (SELECT tstzrange((day + make_interval(mins => $3)) AT TIME ZONE $1,
                                 (day + make_interval(mins => $4)) AT TIME ZONE $1) AS during) t
       ORDER BY day`,
      [timeZone, input.date, input.start, input.end, input.weeks, rules.horizonDays],
    );
    if (slots.some((s) => s.past)) throw new AppError(422, "IN_PAST", "Ce créneau est déjà passé.");
    if (slots.some((s) => s.too_far)) {
      throw new AppError(422, "TOO_FAR", `Les réservations sont ouvertes sur ${rules.horizonDays} jours.`);
    }

    const { rows: quota } = await tx.query<{ n: number }>(
      "SELECT count(*) AS n FROM bookings WHERE user_id = $1 AND cancelled_at IS NULL AND upper(during) > now()",
      [user.id],
    );
    if (quota[0]!.n + input.weeks > rules.maxUpcomingBookings) {
      throw new AppError(409, "QUOTA", `Vous ne pouvez pas dépasser ${rules.maxUpcomingBookings} réservations à venir.`);
    }

    const ranges = slots.map((s) => s.during);
    const { rows: conflicts } = await tx.query<Booking>(
      select("b.room_id = $2 AND b.during && ANY ($3::tstzrange[])"),
      [timeZone, input.roomId, ranges],
    );
    if (conflicts.length > 0) {
      throw new AppError(
        409,
        "SLOT_TAKEN",
        "La salle est déjà réservée sur ce créneau.",
        conflicts.map((c) => ({ date: c.date, start: c.start, end: c.end })),
      );
    }

    const { rows: created } = await tx.query<{ id: number }>(
      `INSERT INTO bookings (room_id, user_id, series_id, title, during)
       SELECT $1, $2, $3, $4, unnest($5::tstzrange[]) RETURNING id`,
      [input.roomId, user.id, input.weeks > 1 ? randomUUID() : null, input.title, ranges],
    );
    const { rows } = await tx.query<Booking>(select("b.id = ANY ($2::bigint[])"), [timeZone, created.map((c) => c.id)]);
    return rows;
  }).catch((error: unknown) => {
    if (violatedConstraint(error) === "bookings_no_overlap") {
      throw new AppError(409, "SLOT_TAKEN", "La salle est déjà réservée sur ce créneau.");
    }
    throw error;
  });
}

/** Annule une réservation, ou toutes les occurrences non commencées de sa série. Renvoie le nombre d'annulations. */
export async function cancelBooking(db: Db, user: User, id: number, wholeSeries: boolean): Promise<number> {
  const { rows } = await db.query<{ user_id: number; series_id: string | null; started: boolean }>(
    "SELECT user_id, series_id, lower(during) <= now() AS started FROM bookings WHERE id = $1 AND cancelled_at IS NULL",
    [id],
  );
  const booking = rows[0];
  if (!booking) throw notFound("Réservation");
  if (booking.user_id !== user.id && user.role !== "admin") {
    throw new AppError(403, "FORBIDDEN", "Seul l'auteur d'une réservation peut l'annuler.");
  }
  const series = wholeSeries ? booking.series_id : null;
  if (booking.started && !series) throw new AppError(409, "ALREADY_STARTED", "Cette réservation a déjà commencé.");
  const { rowCount } = await db.query(
    `UPDATE bookings SET cancelled_at = now()
     WHERE cancelled_at IS NULL AND lower(during) > now() AND (id = $1 OR series_id = $2)`,
    [id, series],
  );
  return rowCount ?? 0;
}
