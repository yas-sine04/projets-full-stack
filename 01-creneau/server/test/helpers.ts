import { randomBytes } from "node:crypto";
import pg from "pg";
import { buildApp } from "../src/app.js";
import { hashPassword, openSession, SESSION_COOKIE, type User } from "../src/auth.js";
import type { Config } from "../src/config.js";
import { createPool, migrate } from "../src/db.js";
import { createRoom, type RoomInput } from "../src/rooms.js";

const ADMIN_URL = process.env.TEST_DATABASE_URL ?? "postgres://postgres:postgres@localhost:5432/postgres";
export const ORIGIN = "http://app.test";
export const PASSWORD = "motdepasse-solide";

// Le hachage est volontairement coûteux : on ne le paie qu'une fois par fichier de test.
const sharedHash = hashPassword(PASSWORD);

/** Une application complète sur sa propre base PostgreSQL jetable. */
export async function startApp(overrides: Partial<Config> = {}) {
  const name = `creneau_test_${randomBytes(6).toString("hex")}`;
  const admin = new pg.Client(ADMIN_URL);
  await admin.connect();
  await admin.query(`CREATE DATABASE ${name}`);
  const url = new URL(ADMIN_URL);
  url.pathname = `/${name}`;

  const config: Config = {
    databaseUrl: url.href,
    host: "127.0.0.1",
    port: 0,
    appOrigin: ORIGIN,
    timeZone: "Europe/Paris",
    trustProxy: false,
    logLevel: "silent",
    authRateLimit: 1000,
    maxUpcomingBookings: 20,
    horizonDays: 400,
    ...overrides,
  };
  const db = createPool(config.databaseUrl);
  await migrate(db);
  const app = await buildApp(config, db);

  // Session ouverte directement en base : le parcours de connexion réel est couvert par auth.test.ts.
  async function as(user: User) {
    const cookies = { [SESSION_COOKIE]: await openSession(db, user.id) };
    return (method: "GET" | "POST" | "PUT" | "DELETE", path: string, payload?: object) =>
      app.inject({ method, url: `/api${path}`, payload, cookies, headers: { origin: ORIGIN } });
  }

  let sequence = 0;
  return {
    app,
    db,
    as,
    async user(role: User["role"] = "member"): Promise<User> {
      const n = ++sequence;
      const { rows } = await db.query<User>(
        "INSERT INTO users (email, name, password_hash, role) VALUES ($1, $2, $3, $4) RETURNING id, email, name, role",
        [`u${n}@demo.test`, `Personne ${n}`, await sharedHash, role],
      );
      return rows[0]!;
    },
    room: (input: Partial<RoomInput> = {}) =>
      createRoom(db, { name: `Salle ${++sequence}`, capacity: 8, equipment: [], opensAt: 480, closesAt: 1200, active: true, ...input }),
    async stop() {
      await app.close();
      await db.end();
      // Sans FORCE : PostgreSQL attend de lui-même la fin des connexions en cours de fermeture.
      await admin.query(`DROP DATABASE ${name}`);
      await admin.end();
    },
  };
}

/** Date locale à Paris, décalée de `days` jours. */
export function day(days: number): string {
  return new Date(Date.now() + days * 86_400_000).toLocaleDateString("sv-SE", { timeZone: "Europe/Paris" });
}
