import { type Db, transaction, violatedConstraint } from "./db.js";
import { AppError, notFound } from "./errors.js";

export interface Room {
  id: number;
  name: string;
  capacity: number;
  equipment: string[];
  opensAt: number;
  closesAt: number;
  active: boolean;
}
export type RoomInput = Omit<Room, "id">;

const COLUMNS = `id, name, capacity, equipment, opens_at AS "opensAt", closes_at AS "closesAt", active`;

function translate(error: unknown): never {
  if (violatedConstraint(error) === "rooms_name_unique") {
    throw new AppError(409, "ROOM_NAME_TAKEN", "Une salle porte déjà ce nom.");
  }
  throw error;
}

export async function listRooms(db: Db, includeInactive: boolean): Promise<Room[]> {
  const { rows } = await db.query<Room>(`SELECT ${COLUMNS} FROM rooms WHERE active OR $1 ORDER BY lower(name)`, [includeInactive]);
  return rows;
}

export async function createRoom(db: Db, r: RoomInput): Promise<Room> {
  const { rows } = await db
    .query<Room>(
      `INSERT INTO rooms (name, capacity, equipment, opens_at, closes_at, active) VALUES ($1, $2, $3, $4, $5, $6) RETURNING ${COLUMNS}`,
      [r.name, r.capacity, r.equipment, r.opensAt, r.closesAt, r.active],
    )
    .catch(translate);
  return rows[0]!;
}

export async function updateRoom(db: Db, id: number, r: RoomInput): Promise<Room> {
  return transaction(db, async (tx) => {
    // Même verrou que la création de réservation : personne ne peut réserver pendant la désactivation.
    const { rowCount } = await tx.query("SELECT 1 FROM rooms WHERE id = $1 FOR NO KEY UPDATE", [id]);
    if (!rowCount) throw notFound("Salle");
    if (!r.active) {
      const { rows } = await tx.query<{ n: number }>(
        "SELECT count(*) AS n FROM bookings WHERE room_id = $1 AND cancelled_at IS NULL AND upper(during) > now()",
        [id],
      );
      if (rows[0]!.n > 0) {
        throw new AppError(409, "ROOM_HAS_BOOKINGS", `Cette salle a encore ${rows[0]!.n} réservation(s) à venir : annulez-les d'abord.`);
      }
    }
    const { rows } = await tx.query<Room>(
      `UPDATE rooms SET name = $2, capacity = $3, equipment = $4, opens_at = $5, closes_at = $6, active = $7
       WHERE id = $1 RETURNING ${COLUMNS}`,
      [id, r.name, r.capacity, r.equipment, r.opensAt, r.closesAt, r.active],
    );
    return rows[0]!;
  }).catch(translate);
}
